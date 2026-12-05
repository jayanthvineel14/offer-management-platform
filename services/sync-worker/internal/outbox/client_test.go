package outbox

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestPendingDecodesEvents(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet || r.URL.Path != "/internal/outbox" || r.URL.Query().Get("limit") != "5" {
			t.Errorf("unexpected request %s %s", r.Method, r.URL)
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `[{"eventId":"e1","eventType":"offer.published","offerId":"o1","offerVersion":2,
			"idempotencyKey":"o1:2","attempts":1,"payload":{"offerId":"o1"},"createdAt":"2026-03-01T10:00:00Z"}]`)
	}))
	defer srv.Close()

	events, err := NewClient(srv.URL+"/", nil).Pending(context.Background(), 5)
	if err != nil {
		t.Fatalf("Pending: %v", err)
	}
	if len(events) != 1 {
		t.Fatalf("got %d events, want 1", len(events))
	}
	e := events[0]
	if e.EventID != "e1" || e.IdempotencyKey != "o1:2" || e.OfferVersion != 2 || e.Attempts != 1 {
		t.Errorf("unexpected event %+v", e)
	}
	if string(e.Payload) != `{"offerId":"o1"}` {
		t.Errorf("payload = %s", e.Payload)
	}
}

func TestAckAndFail(t *testing.T) {
	var gotFail Failure
	var paths, ackBodies []string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		paths = append(paths, r.Method+" "+r.URL.Path)
		if strings.HasSuffix(r.URL.Path, "/fail") {
			if err := json.NewDecoder(r.Body).Decode(&gotFail); err != nil {
				t.Errorf("decode fail body: %v", err)
			}
		}
		if strings.HasSuffix(r.URL.Path, "/ack") {
			body, _ := io.ReadAll(r.Body)
			ackBodies = append(ackBodies, r.Header.Get("Content-Type")+" "+string(body))
		}
		w.WriteHeader(http.StatusOK)
	}))
	defer srv.Close()

	c := NewClient(srv.URL, srv.Client())
	if err := c.Ack(context.Background(), "e1", Ack{}); err != nil {
		t.Fatalf("Ack: %v", err)
	}
	accepted := int64(1002)
	if err := c.Ack(context.Background(), "e3", Ack{AcceptedRows: &accepted}); err != nil {
		t.Fatalf("Ack with rows: %v", err)
	}
	if err := c.Fail(context.Background(), "e2", Failure{Reason: "boom", Attempts: 3}); err != nil {
		t.Fatalf("Fail: %v", err)
	}
	if want := []string{" ", `application/json {"acceptedRows":1002}`}; strings.Join(ackBodies, "|") != strings.Join(want, "|") {
		t.Errorf("ack bodies = %q, want %q", ackBodies, want)
	}
	want := []string{"POST /internal/outbox/e1/ack", "POST /internal/outbox/e3/ack", "POST /internal/outbox/e2/fail"}
	if strings.Join(paths, ",") != strings.Join(want, ",") {
		t.Errorf("paths = %v, want %v", paths, want)
	}
	if gotFail.Reason != "boom" || gotFail.Attempts != 3 || gotFail.Permanent {
		t.Errorf("fail body = %+v", gotFail)
	}
}

func TestNon2xxIsAnError(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		http.Error(w, "nope", http.StatusNotFound)
	}))
	defer srv.Close()

	c := NewClient(srv.URL, nil)
	if err := c.Ack(context.Background(), "missing", Ack{}); err == nil || !strings.Contains(err.Error(), "404") {
		t.Fatalf("Ack error = %v, want 404", err)
	}
	if _, err := c.Pending(context.Background(), 1); err == nil {
		t.Fatal("Pending should fail on 404")
	}
}
