package healthcheck

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
)

func TestURL(t *testing.T) {
	cases := map[string]string{
		":8081":          "http://127.0.0.1:8081/healthz",
		"0.0.0.0:9090":   "http://127.0.0.1:9090/healthz",
		"localhost:8081": "http://localhost:8081/healthz",
	}
	for addr, want := range cases {
		got, err := URL(addr, "/healthz")
		if err != nil || got != want {
			t.Errorf("URL(%q) = %q, %v; want %q", addr, got, err, want)
		}
	}
	if _, err := URL("8081", "/healthz"); err == nil {
		t.Error("expected an error for an address without a port separator")
	}
}

func TestRunReportsHealth(t *testing.T) {
	var healthy atomic.Bool
	healthy.Store(true)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		if !healthy.Load() {
			w.WriteHeader(http.StatusServiceUnavailable)
		}
	}))
	defer srv.Close()
	addr := strings.TrimPrefix(srv.URL, "http://")

	if code := Run(addr, "/healthz"); code != 0 {
		t.Fatalf("Run = %d for a healthy server", code)
	}
	healthy.Store(false)
	if code := Run(addr, "/healthz"); code != 1 {
		t.Fatalf("Run = %d for an unhealthy server", code)
	}
	if err := Probe(context.Background(), "http://127.0.0.1:1/healthz"); err == nil {
		t.Fatal("expected an error when nothing listens")
	}
}
