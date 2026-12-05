package marketingcloud

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"

	"github.com/jayanthvineel14/offer-management-platform/services/sync-worker/internal/mockmc"
)

// fakeClock is a manually advanced clock shared by the client and the mock server.
type fakeClock struct {
	mu  sync.Mutex
	now time.Time
}

func (c *fakeClock) Now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.now
}

func (c *fakeClock) Advance(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.now = c.now.Add(d)
}

func setup(t *testing.T, ttl time.Duration) (*Client, *mockmc.Server, *fakeClock) {
	t.Helper()
	clock := &fakeClock{now: time.Date(2026, 3, 1, 9, 0, 0, 0, time.UTC)}
	mc := mockmc.New(mockmc.Config{ClientID: "id", ClientSecret: "secret", TokenTTL: ttl, Now: clock.Now})
	srv := httptest.NewServer(mc)
	t.Cleanup(srv.Close)
	cfg := Config{AuthURL: srv.URL, RestURL: srv.URL, ClientID: "id", ClientSecret: "secret"}
	return NewClient(cfg, srv.Client(), clock.Now), mc, clock
}

func sampleRow() []Row {
	return []Row{{Keys: map[string]string{"OfferId": "o1", "Version": "1"}, Values: map[string]any{"Name": "Spring cashback"}}}
}

func TestTokenIsCachedAcrossCalls(t *testing.T) {
	c, mc, _ := setup(t, 10*time.Minute)
	ctx := context.Background()
	if err := c.UpsertRows(ctx, "OFFERS", sampleRow()); err != nil {
		t.Fatalf("UpsertRows: %v", err)
	}
	if err := c.EnterJourney(ctx, JourneyEntry{ContactKey: "c", EventDefinitionKey: "evt"}); err != nil {
		t.Fatalf("EnterJourney: %v", err)
	}
	st := mc.State()
	if st.TokenRequests != 1 {
		t.Fatalf("token requests = %d, want 1", st.TokenRequests)
	}
	if len(st.Rows) != 1 || st.Rows[0].DataExtension != "OFFERS" || len(st.JourneyEntries) != 1 {
		t.Fatalf("unexpected state %+v", st)
	}
}

func TestTokenIsRefreshedBeforeExpiry(t *testing.T) {
	c, mc, clock := setup(t, 2*time.Minute)
	ctx := context.Background()
	if err := c.UpsertRows(ctx, "OFFERS", sampleRow()); err != nil {
		t.Fatalf("first call: %v", err)
	}
	// Still well inside the lifetime: cached token is reused.
	clock.Advance(time.Minute)
	if err := c.UpsertRows(ctx, "OFFERS", sampleRow()); err != nil {
		t.Fatalf("second call: %v", err)
	}
	if got := mc.State().TokenRequests; got != 1 {
		t.Fatalf("token requests = %d, want 1", got)
	}
	// Inside the 30s renewal window: a new token is fetched proactively,
	// so the API never sees an expired token.
	clock.Advance(40 * time.Second)
	if err := c.UpsertRows(ctx, "OFFERS", sampleRow()); err != nil {
		t.Fatalf("third call: %v", err)
	}
	st := mc.State()
	if st.TokenRequests != 2 {
		t.Fatalf("token requests = %d, want 2", st.TokenRequests)
	}
	if st.APIRequests != 3 {
		t.Fatalf("api requests = %d, want 3 (no 401 round trip)", st.APIRequests)
	}
}

func TestRevokedTokenIsReplacedAfter401(t *testing.T) {
	c, mc, _ := setup(t, time.Hour)
	ctx := context.Background()
	if err := c.UpsertRows(ctx, "OFFERS", sampleRow()); err != nil {
		t.Fatalf("first call: %v", err)
	}
	mc.ExpireTokens()
	if err := c.UpsertRows(ctx, "OFFERS", sampleRow()); err != nil {
		t.Fatalf("call after revocation: %v", err)
	}
	st := mc.State()
	if st.TokenRequests != 2 {
		t.Fatalf("token requests = %d, want 2", st.TokenRequests)
	}
	if st.APIRequests != 3 {
		t.Fatalf("api requests = %d, want 3 (one rejected with 401)", st.APIRequests)
	}
}

func TestServerErrorsAreRetryableAndBadRequestsAreNot(t *testing.T) {
	c, mc, _ := setup(t, time.Hour)
	ctx := context.Background()

	mc.FailNext(1, http.StatusServiceUnavailable)
	err := c.UpsertRows(ctx, "OFFERS", sampleRow())
	var apiErr *APIError
	if !errors.As(err, &apiErr) || apiErr.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("error = %v, want APIError 503", err)
	}
	if !IsRetryable(err) {
		t.Fatal("503 should be retryable")
	}

	err = c.EnterJourney(ctx, JourneyEntry{}) // missing ContactKey -> 400
	if !errors.As(err, &apiErr) || apiErr.StatusCode != http.StatusBadRequest {
		t.Fatalf("error = %v, want APIError 400", err)
	}
	if IsRetryable(err) {
		t.Fatal("400 should not be retryable")
	}
}

func TestBadCredentialsSurfaceAsRetryableTokenError(t *testing.T) {
	c, _, _ := setup(t, time.Hour)
	c.tokens.clientSecret = "wrong"
	err := c.UpsertRows(context.Background(), "OFFERS", sampleRow())
	var tokenErr *TokenError
	if !errors.As(err, &tokenErr) {
		t.Fatalf("error = %v, want TokenError", err)
	}
	if !IsRetryable(err) {
		t.Fatal("token errors should be retryable")
	}
}

func TestCancelledContextIsNotRetryable(t *testing.T) {
	c, _, _ := setup(t, time.Hour)
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	err := c.UpsertRows(ctx, "OFFERS", sampleRow())
	if err == nil || IsRetryable(err) {
		t.Fatalf("error = %v, want non-retryable cancellation", err)
	}
}

func TestCountRowsFiltersAndRefreshesTheToken(t *testing.T) {
	c, mc, _ := setup(t, time.Hour)
	ctx := context.Background()
	rows := []Row{
		{Keys: map[string]string{"RunId": "r1", "Channel": "EMAIL", "CustomerKey": "a"}},
		{Keys: map[string]string{"RunId": "r1", "Channel": "EMAIL", "CustomerKey": "b"}},
		{Keys: map[string]string{"RunId": "r'2", "Channel": "EMAIL", "CustomerKey": "a"}},
	}
	if err := c.UpsertRows(ctx, "AUD", rows); err != nil {
		t.Fatal(err)
	}
	mc.ExpireTokens()
	n, err := c.CountRows(ctx, "AUD", map[string]string{"RunId": "r1", "Channel": "EMAIL"})
	if err != nil || n != 2 {
		t.Fatalf("CountRows = %d, %v; want 2", n, err)
	}
	if n, err := c.CountRows(ctx, "AUD", map[string]string{"RunId": "r'2"}); err != nil || n != 1 {
		t.Fatalf("quoted value: CountRows = %d, %v; want 1", n, err)
	}
	if st := mc.State(); st.TokenRequests != 2 {
		t.Fatalf("token requests = %d, want 2 (one refresh after the 401)", st.TokenRequests)
	}
	mc.FailOperation("count", 1, http.StatusTooManyRequests)
	if _, err := c.CountRows(ctx, "AUD", nil); !IsRetryable(err) {
		t.Fatalf("429 should be retryable, got %v", err)
	}
}
