package worker

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/marketingcloud"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/metrics"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/mockmc"
	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/outbox"
)

// failNth fails the nth request (1-based) whose path contains match with a 503.
type failNth struct {
	next  http.RoundTripper
	match string
	n     int

	mu   sync.Mutex
	seen int
}

func (f *failNth) RoundTrip(r *http.Request) (*http.Response, error) {
	if strings.Contains(r.URL.Path, f.match) {
		f.mu.Lock()
		f.seen++
		fail := f.seen == f.n
		f.mu.Unlock()
		if fail {
			return &http.Response{StatusCode: http.StatusServiceUnavailable, Body: http.NoBody, Request: r, Header: http.Header{}}, nil
		}
	}
	return f.next.RoundTrip(r)
}

type audienceHarness struct {
	publisher *AudiencePublisher
	mc        *mockmc.Server
	runsDir   string
	metrics   *metrics.Registry
}

func newAudienceHarness(t *testing.T, transport func(http.RoundTripper) http.RoundTripper) *audienceHarness {
	t.Helper()
	mc := mockmc.New(mockmc.Config{ClientID: "id", ClientSecret: "secret", TokenTTL: time.Hour})
	srv := httptest.NewServer(mc)
	t.Cleanup(srv.Close)
	httpClient := srv.Client()
	if transport != nil {
		httpClient = &http.Client{Transport: transport(srv.Client().Transport)}
	}
	reg := &metrics.Registry{}
	runsDir := t.TempDir()
	return &audienceHarness{
		publisher: &AudiencePublisher{
			Client: marketingcloud.NewClient(marketingcloud.Config{
				AuthURL: srv.URL, RestURL: srv.URL, ClientID: "id", ClientSecret: "secret",
			}, httpClient, nil),
			RunsDir:            runsDir,
			DataExtensionKey:   "OFFER_AUDIENCES",
			EventDefinitionKey: "APIEvent-audience-ready",
			BatchSize:          500,
			Metrics:            reg,
		},
		mc:      mc,
		runsDir: runsDir,
		metrics: reg,
	}
}

// writeAudience writes an engine-style audience file and returns its relative name and SHA-256.
func (h *audienceHarness) writeAudience(t *testing.T, runID, offerID string, rows int) (string, string) {
	t.Helper()
	var b strings.Builder
	b.WriteString("customer_key,language,province\n")
	for i := range rows {
		fmt.Fprintf(&b, "%032x,%s,ON\n", i+1, []string{"EN", "FR"}[i%2])
	}
	name := runID + "/audience-" + offerID + "-EMAIL.csv"
	path := filepath.Join(h.runsDir, filepath.FromSlash(name))
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(b.String()), 0o644); err != nil {
		t.Fatal(err)
	}
	sum := sha256.Sum256([]byte(b.String()))
	return name, hex.EncodeToString(sum[:])
}

func audienceEvent(id, runID, offerID, file, sha string, rows int64, seeds []string) outbox.Event {
	payload, _ := json.Marshal(map[string]any{
		"eventId": "evt-" + id, "eventType": EventTypeAudienceDelivery, "runId": runID, "offerId": offerID,
		"offerVersion": 3, "channel": "EMAIL", "sendDate": "2026-04-01", "file": file, "fileSha256": sha,
		"rows": rows, "seedKeys": seeds, "expectedRows": rows + int64(len(seeds)),
	})
	return outbox.Event{
		EventID:        "evt-" + id,
		EventType:      EventTypeAudienceDelivery,
		OfferID:        offerID,
		OfferVersion:   3,
		IdempotencyKey: runID + ":" + offerID + ":EMAIL",
		Payload:        payload,
	}
}

var seeds = []string{"seed-qa", "seed-compliance"}

func TestAudienceIsUploadedReconciledAndStarted(t *testing.T) {
	h := newAudienceHarness(t, nil)
	file, sha := h.writeAudience(t, "run-1", "offer-1", 1201)

	ack, err := h.publisher.Publish(context.Background(), audienceEvent("1", "run-1", "offer-1", file, sha, 1201, seeds))
	if err != nil {
		t.Fatalf("Publish: %v", err)
	}
	if ack.AcceptedRows == nil || *ack.AcceptedRows != 1203 {
		t.Fatalf("accepted rows = %v, want 1203", ack.AcceptedRows)
	}
	st := h.mc.State()
	if st.RowCounts["OFFER_AUDIENCES"] != 1203 {
		t.Fatalf("rows in data extension = %d, want 1203", st.RowCounts["OFFER_AUDIENCES"])
	}
	seedRows, frenchRows := 0, 0
	for _, row := range st.Rows {
		if row.Keys["RunId"] != "run-1" || row.Keys["Channel"] != "EMAIL" {
			t.Fatalf("unexpected row keys %+v", row.Keys)
		}
		if row.Values["IsSeed"] == true {
			seedRows++
		}
		if row.Values["language"] == "FR" {
			frenchRows++
		}
	}
	if seedRows != 2 || frenchRows != 600 {
		t.Fatalf("seed rows = %d, FR rows = %d", seedRows, frenchRows)
	}
	if len(st.JourneyEntries) != 1 {
		t.Fatalf("journey entries = %d, want 1", len(st.JourneyEntries))
	}
	entry := st.JourneyEntries[0]
	if entry.ContactKey != "audience:run-1:offer-1:EMAIL" || entry.EventDefinitionKey != "APIEvent-audience-ready" ||
		entry.Data["Rows"] != float64(1203) {
		t.Fatalf("unexpected journey entry %+v", entry)
	}
	if snap := h.metrics.Snapshot(); snap.AudienceRows != 1201 {
		t.Fatalf("metrics audience rows = %d, want 1201", snap.AudienceRows)
	}
}

func TestARetryResumesAfterTheLastConfirmedBatch(t *testing.T) {
	var failing *failNth
	h := newAudienceHarness(t, func(next http.RoundTripper) http.RoundTripper {
		failing = &failNth{next: next, match: "/hub/v1/dataevents/", n: 2}
		return failing
	})
	file, sha := h.writeAudience(t, "run-2", "offer-1", 1200)
	ev := audienceEvent("2", "run-2", "offer-1", file, sha, 1200, seeds)

	_, err := h.publisher.Publish(context.Background(), ev)
	if err == nil || !retryable(err) {
		t.Fatalf("first attempt error = %v, want a retryable failure", err)
	}
	if got := h.mc.State().RowCounts["OFFER_AUDIENCES"]; got != 500 {
		t.Fatalf("rows after the failed attempt = %d, want 500", got)
	}
	ack, err := h.publisher.Publish(context.Background(), ev)
	if err != nil {
		t.Fatalf("second attempt: %v", err)
	}
	if *ack.AcceptedRows != 1202 {
		t.Fatalf("accepted = %d, want 1202", *ack.AcceptedRows)
	}
	// Upserts: batch 1, failed batch 2, then batches 2 and 3 and the seeds.
	if failing.seen != 5 {
		t.Fatalf("upsert requests = %d, want 5 (batch 1 is not sent again)", failing.seen)
	}
}

func TestAReconciliationMismatchStopsBeforeTheJourney(t *testing.T) {
	h := newAudienceHarness(t, nil)
	file, sha := h.writeAudience(t, "run-3", "offer-1", 40)
	h.mc.DropRows(3)

	_, err := h.publisher.Publish(context.Background(), audienceEvent("3", "run-3", "offer-1", file, sha, 40, seeds))
	var perm *PermanentError
	if !errors.As(err, &perm) {
		t.Fatalf("error = %v, want permanent", err)
	}
	want := "reconciliation failed: Marketing Cloud holds 39 rows for this audience, expected 42 (40 decided + 2 seeds); the journey was not started"
	if perm.Reason != want {
		t.Fatalf("reason = %q", perm.Reason)
	}
	if st := h.mc.State(); len(st.JourneyEntries) != 0 {
		t.Fatalf("journey started despite the mismatch: %+v", st.JourneyEntries)
	}
	if h.metrics.Snapshot().ReconciliationFailures != 1 {
		t.Fatal("reconciliation failure not counted")
	}
}

func TestTheFileMustBeTheOneThatWasDecided(t *testing.T) {
	h := newAudienceHarness(t, nil)
	file, sha := h.writeAudience(t, "run-4", "offer-1", 10)
	path := filepath.Join(h.runsDir, filepath.FromSlash(file))
	if err := os.WriteFile(path, []byte("customer_key\n00000000000000000000000000000001\n"), 0o644); err != nil {
		t.Fatal(err)
	}
	_, err := h.publisher.Publish(context.Background(), audienceEvent("4", "run-4", "offer-1", file, sha, 10, seeds))
	var perm *PermanentError
	if !errors.As(err, &perm) || !strings.Contains(perm.Reason, "the decision recorded "+sha) {
		t.Fatalf("error = %v, want a SHA-256 mismatch", err)
	}
	if st := h.mc.State(); st.APIRequests != 0 {
		t.Fatalf("Marketing Cloud was called %d times", st.APIRequests)
	}
}

func TestRowCountsPathsAndSeedsAreChecked(t *testing.T) {
	h := newAudienceHarness(t, nil)
	file, sha := h.writeAudience(t, "run-5", "offer-1", 10)
	cases := map[string]outbox.Event{
		"audience file has 10 rows, the decision recorded 11":                audienceEvent("5", "run-5", "offer-1", file, sha, 11, seeds),
		"is outside the runs directory":                                      audienceEvent("6", "run-5", "offer-1", "../outside.csv", sha, 10, seeds),
		"delivery has no seed contacts; every audience must include them":    audienceEvent("7", "run-5", "offer-1", file, sha, 10, nil),
		"payload is missing runId":                                           audienceEvent("8", "", "offer-1", file, sha, 10, seeds),
		"payload has no valid fileSha256":                                    audienceEvent("9", "run-5", "offer-1", file, "abc", 10, seeds),
		"open audience file: open " + filepath.Join(h.runsDir, "run-5/none"): audienceEvent("10", "run-5", "offer-1", "run-5/none", sha, 10, seeds),
	}
	for want, ev := range cases {
		_, err := h.publisher.Publish(context.Background(), ev)
		var perm *PermanentError
		if !errors.As(err, &perm) || !strings.Contains(perm.Reason, want) {
			t.Errorf("error = %v, want permanent error containing %q", err, want)
		}
	}
}

func TestRouterSendsEachTypeToItsPublisher(t *testing.T) {
	h := newAudienceHarness(t, nil)
	file, sha := h.writeAudience(t, "run-6", "offer-1", 5)
	router := Router{Offers: offerPublisherFunc(func() {}), Audiences: h.publisher}
	ack, err := router.Publish(context.Background(), audienceEvent("11", "run-6", "offer-1", file, sha, 5, seeds))
	if err != nil || *ack.AcceptedRows != 7 {
		t.Fatalf("audience via router: %v, %v", ack, err)
	}
	_, err = router.Publish(context.Background(), outbox.Event{EventType: "offer.retired"})
	var perm *PermanentError
	if !errors.As(err, &perm) || perm.Reason != `unsupported event type "offer.retired"` {
		t.Fatalf("unknown type error = %v", err)
	}
	if AudienceRunID(audienceEvent("12", "run-6", "o", file, sha, 5, seeds)) != "run-6" ||
		AudienceRunID(outbox.Event{EventType: EventTypeOfferPublished}) != "" {
		t.Fatal("AudienceRunID")
	}
}

type offerPublisherFunc func()

func (f offerPublisherFunc) Publish(context.Context, outbox.Event) (outbox.Ack, error) {
	f()
	return outbox.Ack{}, nil
}

// TestTheEngineGoldenAudienceFileUploads reads an audience file exactly as
// decision-engine writes it (the engine's golden test pins the same bytes), so
// a change to the engine's output format breaks this test too.
func TestTheEngineGoldenAudienceFileUploads(t *testing.T) {
	const offerID = "00000000-0000-4000-8000-00000000000a"
	golden := filepath.Join("..", "..", "..", "decision-engine", "src", "test", "resources", "golden", "expected",
		"audience-"+offerID+"-EMAIL.csv")
	content, err := os.ReadFile(golden)
	if err != nil {
		t.Fatalf("read the engine's golden audience: %v", err)
	}
	h := newAudienceHarness(t, nil)
	name := "golden-run/audience-" + offerID + "-EMAIL.csv"
	path := filepath.Join(h.runsDir, filepath.FromSlash(name))
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, content, 0o644); err != nil {
		t.Fatal(err)
	}
	sum := sha256.Sum256(content)
	rows := int64(strings.Count(string(content), "\n") - 1)

	ack, err := h.publisher.Publish(context.Background(),
		audienceEvent("golden", "golden-run", offerID, name, hex.EncodeToString(sum[:]), rows, seeds))
	if err != nil {
		t.Fatalf("Publish: %v", err)
	}
	if want := rows + int64(len(seeds)); ack.AcceptedRows == nil || *ack.AcceptedRows != want {
		t.Fatalf("accepted rows = %v, want %d", ack.AcceptedRows, want)
	}
	for _, row := range h.mc.State().Rows {
		if row.Values["IsSeed"] == true {
			continue
		}
		if len(fmt.Sprint(row.Keys["CustomerKey"])) != 32 || row.Values["language"] == nil || row.Values["province"] == nil {
			t.Fatalf("row does not carry the key and personalization fields: %+v", row)
		}
	}
}
