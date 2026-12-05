package metrics

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestTextExposition(t *testing.T) {
	var r Registry
	r.IncProcessed(time.Unix(1_700_000_000, 0))
	r.IncProcessed(time.Unix(1_700_000_100, 0))
	r.IncFailed()
	r.IncDuplicate()

	var sb strings.Builder
	if err := r.WriteText(&sb); err != nil {
		t.Fatalf("WriteText: %v", err)
	}
	out := sb.String()
	for _, want := range []string{
		"# TYPE events_processed_total counter\nevents_processed_total 2\n",
		"# TYPE events_failed_total counter\nevents_failed_total 1\n",
		"# TYPE events_duplicate_total counter\nevents_duplicate_total 1\n",
		"# TYPE last_success_timestamp gauge\nlast_success_timestamp 1700000100\n",
		"# HELP events_processed_total ",
	} {
		if !strings.Contains(out, want) {
			t.Errorf("output missing %q\n%s", want, out)
		}
	}
}

func TestHandlerSetsContentType(t *testing.T) {
	var r Registry
	srv := httptest.NewServer(r.Handler())
	defer srv.Close()

	resp, err := http.Get(srv.URL)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)

	if ct := resp.Header.Get("Content-Type"); !strings.HasPrefix(ct, "text/plain; version=0.0.4") {
		t.Errorf("Content-Type = %q", ct)
	}
	if !strings.Contains(string(body), "last_success_timestamp 0\n") {
		t.Errorf("expected zero timestamp before first success, got:\n%s", body)
	}
}
