package config

import (
	"log/slog"
	"strings"
	"testing"
	"time"
)

func lookupFrom(m map[string]string) LookupFunc {
	return func(key string) (string, bool) {
		v, ok := m[key]
		return v, ok
	}
}

func TestWorkerDefaults(t *testing.T) {
	c, err := LoadWorker(lookupFrom(map[string]string{
		"MC_CLIENT_ID":     "client",
		"MC_CLIENT_SECRET": "secret",
	}))
	if err != nil {
		t.Fatalf("LoadWorker: %v", err)
	}
	if c.OfferServiceURL != "http://localhost:8080" || c.PollInterval != 2*time.Second ||
		c.BatchSize != 10 || c.MaxAttempts != 5 || c.LogLevel != slog.LevelInfo {
		t.Errorf("unexpected defaults %+v", c)
	}
	if c.RunsDir != "data/runs" || c.AudienceDataExtensionKey != "OFFER_AUDIENCES" ||
		c.AudienceEventDefinitionKey != "APIEvent-audience-ready" || c.AudienceBatchSize != 500 {
		t.Errorf("unexpected audience defaults %+v", c)
	}
}

func TestAudienceBatchSizeIsBounded(t *testing.T) {
	_, err := LoadWorker(lookupFrom(map[string]string{
		"MC_CLIENT_ID": "client", "MC_CLIENT_SECRET": "secret", "AUDIENCE_BATCH_SIZE": "5001",
	}))
	if err == nil || !strings.Contains(err.Error(), "AUDIENCE_BATCH_SIZE must be an integer between 1 and 5000") {
		t.Fatalf("error = %v", err)
	}
}

func TestWorkerOverrides(t *testing.T) {
	c, err := LoadWorker(lookupFrom(map[string]string{
		"OFFER_SERVICE_URL": "http://offer-service:8080",
		"MC_CLIENT_ID":      "client",
		"MC_CLIENT_SECRET":  "secret",
		"POLL_INTERVAL":     "500ms",
		"MAX_ATTEMPTS":      "7",
		"BACKOFF_BASE":      "1s",
		"BACKOFF_MAX":       "30s",
		"LOG_LEVEL":         "debug",
	}))
	if err != nil {
		t.Fatalf("LoadWorker: %v", err)
	}
	if c.OfferServiceURL != "http://offer-service:8080" || c.PollInterval != 500*time.Millisecond ||
		c.MaxAttempts != 7 || c.BackoffMax != 30*time.Second || c.LogLevel != slog.LevelDebug {
		t.Errorf("overrides not applied: %+v", c)
	}
}

func TestWorkerReportsEveryProblem(t *testing.T) {
	_, err := LoadWorker(lookupFrom(map[string]string{
		"OFFER_SERVICE_URL": "offer-service:8080",
		"POLL_INTERVAL":     "soon",
		"BATCH_SIZE":        "0",
		"BACKOFF_BASE":      "5s",
		"BACKOFF_MAX":       "1s",
	}))
	if err == nil {
		t.Fatal("expected an error")
	}
	for _, want := range []string{"MC_CLIENT_ID", "MC_CLIENT_SECRET", "OFFER_SERVICE_URL", "POLL_INTERVAL", "BATCH_SIZE", "BACKOFF_MAX"} {
		if !strings.Contains(err.Error(), want) {
			t.Errorf("error does not mention %s: %v", want, err)
		}
	}
}

func TestMockConfig(t *testing.T) {
	c, err := LoadMock(lookupFrom(map[string]string{
		"MOCK_MC_CLIENT_ID":     "client",
		"MOCK_MC_CLIENT_SECRET": "secret",
		"MOCK_MC_FAIL_FIRST":    "3",
	}))
	if err != nil {
		t.Fatalf("LoadMock: %v", err)
	}
	if c.ListenAddr != ":9090" || c.FailFirst != 3 || c.FailStatus != 503 || c.TokenTTL != 20*time.Minute {
		t.Errorf("unexpected mock config %+v", c)
	}
	if _, err := LoadMock(lookupFrom(map[string]string{"MOCK_MC_FAIL_STATUS": "200"})); err == nil {
		t.Error("expected errors for missing credentials and invalid status")
	}
}
