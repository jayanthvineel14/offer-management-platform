package worker

import (
	"context"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/idempotency"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/marketingcloud"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/metrics"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/mockmc"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/outbox"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/retry"
)

// fakeOfferService implements the internal outbox endpoints of offer-service.
type fakeOfferService struct {
	mu sync.Mutex
	// pending is what GET /internal/outbox returns.
	pending []outbox.Event
	// keepAcked keeps acknowledged events pending, which simulates an ack
	// that offer-service never received.
	keepAcked bool
	acks      map[string]int
	ackBodies map[string]string
	failures  []outbox.Failure
	failedIDs []string
}

func newFakeOfferService(t *testing.T, events ...outbox.Event) (*fakeOfferService, *httptest.Server) {
	t.Helper()
	f := &fakeOfferService{pending: events, acks: make(map[string]int), ackBodies: make(map[string]string)}
	mux := http.NewServeMux()
	mux.HandleFunc("GET /internal/outbox", func(w http.ResponseWriter, _ *http.Request) {
		f.mu.Lock()
		defer f.mu.Unlock()
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(f.pending)
	})
	mux.HandleFunc("POST /internal/outbox/{id}/ack", func(w http.ResponseWriter, r *http.Request) {
		f.mu.Lock()
		defer f.mu.Unlock()
		id := r.PathValue("id")
		f.acks[id]++
		body, _ := io.ReadAll(r.Body)
		f.ackBodies[id] = string(body)
		if !f.keepAcked {
			f.remove(id)
		}
		w.WriteHeader(http.StatusOK)
	})
	mux.HandleFunc("POST /internal/outbox/{id}/fail", func(w http.ResponseWriter, r *http.Request) {
		f.mu.Lock()
		defer f.mu.Unlock()
		var body outbox.Failure
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		f.failures = append(f.failures, body)
		f.failedIDs = append(f.failedIDs, r.PathValue("id"))
		f.remove(r.PathValue("id"))
		w.WriteHeader(http.StatusOK)
	})
	srv := httptest.NewServer(mux)
	t.Cleanup(srv.Close)
	return f, srv
}

func (f *fakeOfferService) remove(id string) {
	kept := f.pending[:0]
	for _, e := range f.pending {
		if e.EventID != id {
			kept = append(kept, e)
		}
	}
	f.pending = kept
}

func (f *fakeOfferService) setKeepAcked(keep bool) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.keepAcked = keep
}

func (f *fakeOfferService) ackCount(id string) int {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.acks[id]
}

func (f *fakeOfferService) failureList() []outbox.Failure {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]outbox.Failure(nil), f.failures...)
}

type harness struct {
	worker    *Worker
	offers    *fakeOfferService
	mc        *mockmc.Server
	metrics   *metrics.Registry
	statePath string
}

func newHarness(t *testing.T, events ...outbox.Event) *harness {
	t.Helper()
	offers, offerSrv := newFakeOfferService(t, events...)
	mc := mockmc.New(mockmc.Config{ClientID: "id", ClientSecret: "secret", TokenTTL: time.Hour})
	mcSrv := httptest.NewServer(mc)
	t.Cleanup(mcSrv.Close)

	statePath := filepath.Join(t.TempDir(), "processed-keys.json")
	store, err := idempotency.Open(statePath)
	if err != nil {
		t.Fatal(err)
	}
	reg := &metrics.Registry{}
	mcClient := marketingcloud.NewClient(marketingcloud.Config{
		AuthURL: mcSrv.URL, RestURL: mcSrv.URL, ClientID: "id", ClientSecret: "secret",
	}, mcSrv.Client(), nil)

	w := &Worker{
		Outbox: outbox.NewClient(offerSrv.URL, offerSrv.Client()),
		Publisher: &MarketingCloudPublisher{
			Client:             mcClient,
			DataExtensionKey:   "OFFERS",
			EventDefinitionKey: "APIEvent-offer-published",
		},
		Store:        store,
		Metrics:      reg,
		Backoff:      retry.Backoff{Base: time.Millisecond, Max: 4 * time.Millisecond},
		MaxAttempts:  3,
		BatchSize:    10,
		PollInterval: 10 * time.Millisecond,
		Logger:       slog.New(slog.NewTextHandler(io.Discard, nil)),
	}
	return &harness{worker: w, offers: offers, mc: mc, metrics: reg, statePath: statePath}
}

func publishedEvent(id string, attempts int) outbox.Event {
	payload := `{"offerId":"offer-` + id + `","version":2,"contentHash":"abc123","publishedAt":"2026-03-01T10:00:00Z",
		"offer":{"name":"Spring cashback","productCode":"CC-CASHBACK","startDate":"2026-04-01","endDate":"2026-04-30",
		"budgetCap":250000,"terms":{"creditLimitMax":15000,"introRate":1.99},"disclaimer":"Standard APR applies after 6 months.",
		"messages":{"SMS":{"body":"Reply STOP to opt out.","subject":null}},"eligibility":[{"type":"MIN_AGE","values":["18"]}]},
		"audience":{"segmentCode":"MASS_RETAIL","channels":["EMAIL","SMS"],"controlGroupPercent":10,"priority":50,
		"valueScore":120.5,"audienceCap":250000}}`
	return outbox.Event{
		EventID:        "evt-" + id,
		EventType:      EventTypeOfferPublished,
		OfferID:        "offer-" + id,
		OfferVersion:   2,
		IdempotencyKey: "offer-" + id + ":2",
		Attempts:       attempts,
		Payload:        json.RawMessage(payload),
	}
}

func TestDeliversEventAndAcknowledges(t *testing.T) {
	h := newHarness(t, publishedEvent("1", 0))

	n, err := h.worker.RunOnce(context.Background())
	if err != nil || n != 1 {
		t.Fatalf("RunOnce = %d, %v", n, err)
	}
	if got := h.offers.ackCount("evt-1"); got != 1 {
		t.Fatalf("acks = %d, want 1", got)
	}
	st := h.mc.State()
	if len(st.Rows) != 1 || len(st.JourneyEntries) != 1 {
		t.Fatalf("mock state = %+v", st)
	}
	row := st.Rows[0]
	if row.DataExtension != "OFFERS" || row.Keys["OfferId"] != "offer-1" || row.Keys["Version"] != "2" {
		t.Errorf("unexpected row keys %+v", row)
	}
	if row.Values["Terms"] != `{"creditLimitMax":15000,"introRate":1.99}` || row.Values["Channels"] != "EMAIL,SMS" ||
		row.Values["ValueScore"] != "120.5" || row.Values["Disclaimer"] != "Standard APR applies after 6 months." {
		t.Errorf("unexpected row values %+v", row.Values)
	}
	if entry := st.JourneyEntries[0]; entry.ContactKey != "MASS_RETAIL" || entry.EventDefinitionKey != "APIEvent-offer-published" {
		t.Errorf("unexpected journey entry %+v", entry)
	}
	if snap := h.metrics.Snapshot(); snap.Processed != 1 || snap.Failed != 0 || snap.LastSuccess == 0 {
		t.Errorf("metrics = %+v", snap)
	}

	reopened, err := idempotency.Open(h.statePath)
	if err != nil {
		t.Fatal(err)
	}
	if !reopened.Seen("offer-1:2") {
		t.Error("idempotency key was not persisted")
	}
}

func TestRetriesTransientFailureThenSucceeds(t *testing.T) {
	h := newHarness(t, publishedEvent("1", 0))
	h.mc.FailNext(2, http.StatusServiceUnavailable)

	if _, err := h.worker.RunOnce(context.Background()); err != nil {
		t.Fatal(err)
	}
	if got := h.offers.ackCount("evt-1"); got != 1 {
		t.Fatalf("acks = %d, want 1", got)
	}
	if f := h.offers.failureList(); len(f) != 0 {
		t.Fatalf("unexpected failure reports %+v", f)
	}
	st := h.mc.State()
	if st.FailedRequests != 2 || len(st.JourneyEntries) != 1 {
		t.Fatalf("mock state = %+v", st)
	}
	if snap := h.metrics.Snapshot(); snap.Processed != 1 || snap.Failed != 0 {
		t.Errorf("metrics = %+v", snap)
	}
}

func TestReportsFailureAfterMaxAttempts(t *testing.T) {
	// The event already used 2 attempts in an earlier poll cycle.
	h := newHarness(t, publishedEvent("1", 2))
	h.mc.FailNext(100, http.StatusServiceUnavailable)

	if _, err := h.worker.RunOnce(context.Background()); err != nil {
		t.Fatal(err)
	}
	if got := h.offers.ackCount("evt-1"); got != 0 {
		t.Fatalf("acks = %d, want 0", got)
	}
	failures := h.offers.failureList()
	if len(failures) != 1 {
		t.Fatalf("failure reports = %d, want 1", len(failures))
	}
	if f := failures[0]; f.Attempts != 5 || f.Permanent || f.Reason == "" {
		t.Errorf("failure = %+v, want 5 cumulative attempts, not permanent", f)
	}
	if got := h.mc.State().FailedRequests; got != 3 {
		t.Errorf("mock saw %d attempts, want MaxAttempts=3", got)
	}
	if snap := h.metrics.Snapshot(); snap.Failed != 1 || snap.Processed != 0 {
		t.Errorf("metrics = %+v", snap)
	}
}

func TestDuplicateEventIsNotResent(t *testing.T) {
	h := newHarness(t, publishedEvent("1", 0))
	h.offers.setKeepAcked(true) // the first ack is "lost"

	for range 2 {
		if _, err := h.worker.RunOnce(context.Background()); err != nil {
			t.Fatal(err)
		}
	}
	st := h.mc.State()
	if len(st.JourneyEntries) != 1 {
		t.Fatalf("journey entries = %d, want 1", len(st.JourneyEntries))
	}
	if got := h.offers.ackCount("evt-1"); got != 2 {
		t.Fatalf("acks = %d, want 2 (re-acknowledged)", got)
	}
	if snap := h.metrics.Snapshot(); snap.Processed != 1 || snap.Duplicates != 1 {
		t.Errorf("metrics = %+v", snap)
	}
}

func TestDuplicateSurvivesWorkerRestart(t *testing.T) {
	h := newHarness(t, publishedEvent("1", 0))
	h.offers.setKeepAcked(true)
	if _, err := h.worker.RunOnce(context.Background()); err != nil {
		t.Fatal(err)
	}

	// A new worker process loads the persisted keys from disk.
	store, err := idempotency.Open(h.statePath)
	if err != nil {
		t.Fatal(err)
	}
	h.worker.Store = store
	if _, err := h.worker.RunOnce(context.Background()); err != nil {
		t.Fatal(err)
	}
	if got := len(h.mc.State().JourneyEntries); got != 1 {
		t.Fatalf("journey entries = %d, want 1", got)
	}
}

func TestClientErrorIsReportedAsPermanentWithoutRetry(t *testing.T) {
	h := newHarness(t, publishedEvent("1", 0))
	h.mc.FailNext(1, http.StatusBadRequest)

	if _, err := h.worker.RunOnce(context.Background()); err != nil {
		t.Fatal(err)
	}
	failures := h.offers.failureList()
	if len(failures) != 1 || !failures[0].Permanent || failures[0].Attempts != 1 {
		t.Fatalf("failures = %+v, want one permanent failure after 1 attempt", failures)
	}
	if got := h.mc.State().APIRequests; got != 1 {
		t.Fatalf("api requests = %d, want 1", got)
	}
}

func TestMalformedPayloadIsReportedWithoutCallingMarketingCloud(t *testing.T) {
	ev := publishedEvent("1", 0)
	ev.Payload = json.RawMessage(`{"version":2,"offer":{},"audience":{}}`)
	h := newHarness(t, ev)

	if _, err := h.worker.RunOnce(context.Background()); err != nil {
		t.Fatal(err)
	}
	failures := h.offers.failureList()
	if len(failures) != 1 || !failures[0].Permanent {
		t.Fatalf("failures = %+v, want one permanent failure", failures)
	}
	if st := h.mc.State(); st.APIRequests != 0 || st.TokenRequests != 0 {
		t.Fatalf("Marketing Cloud was called: %+v", st)
	}
}

func TestShutdownDuringBackoffLeavesEventPending(t *testing.T) {
	h := newHarness(t, publishedEvent("1", 0))
	h.mc.FailNext(100, http.StatusServiceUnavailable)
	h.worker.Backoff = retry.Backoff{Base: time.Hour, Max: time.Hour, Rand: func(n int64) int64 { return n - 1 }}

	ctx, cancel := context.WithCancel(context.Background())
	timer := time.AfterFunc(50*time.Millisecond, cancel)
	defer timer.Stop()

	start := time.Now()
	if _, err := h.worker.RunOnce(ctx); err != nil {
		t.Fatal(err)
	}
	if time.Since(start) > 5*time.Second {
		t.Fatal("RunOnce did not stop promptly on cancellation")
	}
	if f := h.offers.failureList(); len(f) != 0 {
		t.Fatalf("failure reported during shutdown: %+v", f)
	}
	if got := h.offers.ackCount("evt-1"); got != 0 {
		t.Fatalf("acks = %d, want 0", got)
	}
}

func TestRunPollsUntilCancelled(t *testing.T) {
	h := newHarness(t, publishedEvent("1", 0), publishedEvent("2", 0))
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- h.worker.Run(ctx) }()

	deadline := time.Now().Add(5 * time.Second)
	for h.offers.ackCount("evt-1") == 0 || h.offers.ackCount("evt-2") == 0 {
		if time.Now().After(deadline) {
			cancel()
			t.Fatal("events were not acknowledged in time")
		}
		time.Sleep(5 * time.Millisecond)
	}
	cancel()
	select {
	case err := <-done:
		if err != nil {
			t.Fatalf("Run returned %v", err)
		}
	case <-time.After(5 * time.Second):
		t.Fatal("Run did not return after cancellation")
	}
	if got := len(h.mc.State().JourneyEntries); got != 2 {
		t.Fatalf("journey entries = %d, want 2", got)
	}
}

func TestAfterAPermanentAudienceFailureTheRestOfTheRunIsLeftAlone(t *testing.T) {
	audiences := newAudienceHarness(t, nil)
	goodFile, goodSHA := audiences.writeAudience(t, "run-b", "offer-1", 20)
	broken := audienceEvent("a1", "run-a", "offer-1", goodFile, strings.Repeat("0", 64), 20, seeds)
	sameRun := audienceEvent("a2", "run-a", "offer-2", goodFile, goodSHA, 20, seeds)
	otherRun := audienceEvent("b1", "run-b", "offer-1", goodFile, goodSHA, 20, seeds)

	h := newHarness(t, broken, sameRun, otherRun)
	h.worker.Publisher = Router{Offers: h.worker.Publisher, Audiences: audiences.publisher}
	h.worker.Group = AudienceRunID
	if _, err := h.worker.RunOnce(context.Background()); err != nil {
		t.Fatal(err)
	}
	h.offers.mu.Lock()
	defer h.offers.mu.Unlock()
	if strings.Join(h.offers.failedIDs, ",") != "evt-a1" || !h.offers.failures[0].Permanent {
		t.Fatalf("failures = %v %+v, want only evt-a1, permanent", h.offers.failedIDs, h.offers.failures)
	}
	if h.offers.acks["evt-a2"] != 0 {
		t.Fatal("an audience of the failed run was delivered")
	}
	if h.offers.acks["evt-b1"] != 1 || h.offers.ackBodies["evt-b1"] != `{"acceptedRows":22}` {
		t.Fatalf("other run ack = %d %q", h.offers.acks["evt-b1"], h.offers.ackBodies["evt-b1"])
	}
}
