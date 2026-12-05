// Package config reads worker and mock server settings from environment variables.
package config

import (
	"errors"
	"fmt"
	"log/slog"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// Default listen addresses, shared with the healthcheck subcommands.
const (
	DefaultWorkerListenAddr = ":8081"
	DefaultMockListenAddr   = ":9090"
)

// LookupFunc matches os.LookupEnv.
type LookupFunc func(key string) (string, bool)

// Worker holds the sync-worker settings.
type Worker struct {
	OfferServiceURL    string
	MCAuthURL          string
	MCRestURL          string
	MCClientID         string
	MCClientSecret     string
	MCAccountID        string
	DataExtensionKey   string
	EventDefinitionKey string
	// Audience delivery: where the decision engine writes run outputs, the
	// data extension audiences are loaded into, the journey entry event that
	// starts their journey, and how many rows go in one upsert request.
	RunsDir                    string
	AudienceDataExtensionKey   string
	AudienceEventDefinitionKey string
	AudienceBatchSize          int
	PollInterval               time.Duration
	BatchSize                  int
	MaxAttempts                int
	BackoffBase                time.Duration
	BackoffMax                 time.Duration
	HTTPTimeout                time.Duration
	StateFile                  string
	ListenAddr                 string
	LogLevel                   slog.Level
}

// LoadWorker reads the worker configuration. All problems are reported together.
func LoadWorker(lookup LookupFunc) (Worker, error) {
	e := &env{lookup: lookup}
	c := Worker{
		OfferServiceURL:            e.url("OFFER_SERVICE_URL", "http://localhost:8080"),
		MCAuthURL:                  e.url("MC_AUTH_URL", "http://localhost:9090"),
		MCRestURL:                  e.url("MC_REST_URL", "http://localhost:9090"),
		MCClientID:                 e.required("MC_CLIENT_ID"),
		MCClientSecret:             e.required("MC_CLIENT_SECRET"),
		MCAccountID:                e.str("MC_ACCOUNT_ID", ""),
		DataExtensionKey:           e.str("MC_DATA_EXTENSION_KEY", "OFFERS"),
		EventDefinitionKey:         e.str("MC_EVENT_DEFINITION_KEY", "APIEvent-offer-published"),
		RunsDir:                    e.str("RUNS_DIR", "data/runs"),
		AudienceDataExtensionKey:   e.str("MC_AUDIENCE_DATA_EXTENSION_KEY", "OFFER_AUDIENCES"),
		AudienceEventDefinitionKey: e.str("MC_AUDIENCE_EVENT_DEFINITION_KEY", "APIEvent-audience-ready"),
		AudienceBatchSize:          e.integer("AUDIENCE_BATCH_SIZE", 500, 1, 5000),
		PollInterval:               e.duration("POLL_INTERVAL", 2*time.Second),
		BatchSize:                  e.integer("BATCH_SIZE", 10, 1, 100),
		MaxAttempts:                e.integer("MAX_ATTEMPTS", 5, 1, 20),
		BackoffBase:                e.duration("BACKOFF_BASE", 200*time.Millisecond),
		BackoffMax:                 e.duration("BACKOFF_MAX", 10*time.Second),
		HTTPTimeout:                e.duration("HTTP_TIMEOUT", 10*time.Second),
		StateFile:                  e.str("STATE_FILE", "data/processed-keys.json"),
		ListenAddr:                 e.str("LISTEN_ADDR", DefaultWorkerListenAddr),
		LogLevel:                   e.level("LOG_LEVEL", slog.LevelInfo),
	}
	if c.BackoffMax < c.BackoffBase {
		e.errs = append(e.errs, fmt.Errorf("BACKOFF_MAX (%s) must not be smaller than BACKOFF_BASE (%s)", c.BackoffMax, c.BackoffBase))
	}
	return c, errors.Join(e.errs...)
}

// Mock holds the mock Marketing Cloud settings.
type Mock struct {
	ListenAddr   string
	ClientID     string
	ClientSecret string
	TokenTTL     time.Duration
	FailFirst    int
	FailStatus   int
}

// LoadMock reads the mock server configuration.
func LoadMock(lookup LookupFunc) (Mock, error) {
	e := &env{lookup: lookup}
	c := Mock{
		ListenAddr:   e.str("MOCK_MC_ADDR", DefaultMockListenAddr),
		ClientID:     e.required("MOCK_MC_CLIENT_ID"),
		ClientSecret: e.required("MOCK_MC_CLIENT_SECRET"),
		TokenTTL:     e.duration("MOCK_MC_TOKEN_TTL", 20*time.Minute),
		FailFirst:    e.integer("MOCK_MC_FAIL_FIRST", 0, 0, 1000),
		FailStatus:   e.integer("MOCK_MC_FAIL_STATUS", 503, 400, 599),
	}
	return c, errors.Join(e.errs...)
}

type env struct {
	lookup LookupFunc
	errs   []error
}

func (e *env) raw(key string) (string, bool) {
	v, ok := e.lookup(key)
	v = strings.TrimSpace(v)
	return v, ok && v != ""
}

func (e *env) str(key, def string) string {
	if v, ok := e.raw(key); ok {
		return v
	}
	return def
}

func (e *env) required(key string) string {
	v, ok := e.raw(key)
	if !ok {
		e.errs = append(e.errs, fmt.Errorf("%s is required", key))
	}
	return v
}

func (e *env) url(key, def string) string {
	v := e.str(key, def)
	u, err := url.Parse(v)
	if err != nil || (u.Scheme != "http" && u.Scheme != "https") || u.Host == "" {
		e.errs = append(e.errs, fmt.Errorf("%s must be an absolute http(s) URL, got %q", key, v))
	}
	return v
}

func (e *env) duration(key string, def time.Duration) time.Duration {
	v, ok := e.raw(key)
	if !ok {
		return def
	}
	d, err := time.ParseDuration(v)
	if err != nil || d <= 0 {
		e.errs = append(e.errs, fmt.Errorf("%s must be a positive duration such as 500ms or 2s, got %q", key, v))
		return def
	}
	return d
}

func (e *env) integer(key string, def, lo, hi int) int {
	v, ok := e.raw(key)
	if !ok {
		return def
	}
	n, err := strconv.Atoi(v)
	if err != nil || n < lo || n > hi {
		e.errs = append(e.errs, fmt.Errorf("%s must be an integer between %d and %d, got %q", key, lo, hi, v))
		return def
	}
	return n
}

func (e *env) level(key string, def slog.Level) slog.Level {
	v, ok := e.raw(key)
	if !ok {
		return def
	}
	var l slog.Level
	if err := l.UnmarshalText([]byte(v)); err != nil {
		e.errs = append(e.errs, fmt.Errorf("%s must be debug, info, warn or error, got %q", key, v))
		return def
	}
	return l
}

// ListenAddr returns the value of key from the environment, or def when unset.
// The healthcheck subcommands use it without loading the full configuration.
func ListenAddr(lookup LookupFunc, key, def string) string {
	return (&env{lookup: lookup}).str(key, def)
}
