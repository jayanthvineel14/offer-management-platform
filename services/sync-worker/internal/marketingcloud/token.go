package marketingcloud

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"strings"
	"sync"
	"time"
)

// TokenSource fetches OAuth2 client-credentials tokens and caches them until
// shortly before they expire. Concurrent callers share one fetch.
type TokenSource struct {
	authURL      string
	clientID     string
	clientSecret string
	accountID    string
	http         *http.Client
	now          func() time.Time
	// skew renews the token this long before it actually expires, so a
	// request never leaves with a token that dies in flight.
	skew time.Duration

	mu     sync.Mutex
	token  string
	expiry time.Time
}

// TokenError wraps a failure to obtain a token. It is always treated as
// retryable because it says nothing about the event being delivered.
type TokenError struct {
	Err error
}

func (e *TokenError) Error() string { return "fetch access token: " + e.Err.Error() }
func (e *TokenError) Unwrap() error { return e.Err }

// Token returns a valid access token, fetching a new one when needed.
func (ts *TokenSource) Token(ctx context.Context) (string, error) {
	ts.mu.Lock()
	defer ts.mu.Unlock()
	if ts.token != "" && ts.now().Before(ts.expiry.Add(-ts.skew)) {
		return ts.token, nil
	}
	token, expiresIn, err := ts.fetch(ctx)
	if err != nil {
		return "", &TokenError{Err: err}
	}
	ts.token = token
	ts.expiry = ts.now().Add(expiresIn)
	return token, nil
}

// Invalidate drops token from the cache if it is still the cached token.
// Comparing first avoids discarding a newer token another goroutine fetched.
func (ts *TokenSource) Invalidate(token string) {
	ts.mu.Lock()
	defer ts.mu.Unlock()
	if ts.token == token {
		ts.token = ""
		ts.expiry = time.Time{}
	}
}

type tokenResponse struct {
	AccessToken string `json:"access_token"`
	TokenType   string `json:"token_type"`
	ExpiresIn   int    `json:"expires_in"`
}

func (ts *TokenSource) fetch(ctx context.Context) (string, time.Duration, error) {
	body := map[string]string{
		"grant_type":    "client_credentials",
		"client_id":     ts.clientID,
		"client_secret": ts.clientSecret,
	}
	if ts.accountID != "" {
		body["account_id"] = ts.accountID
	}
	data, err := json.Marshal(body)
	if err != nil {
		return "", 0, err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, strings.TrimRight(ts.authURL, "/")+"/v2/token", bytes.NewReader(data))
	if err != nil {
		return "", 0, err
	}
	req.Header.Set("Content-Type", "application/json")
	resp, err := ts.http.Do(req)
	if err != nil {
		return "", 0, err
	}
	defer drain(resp.Body)
	if resp.StatusCode != http.StatusOK {
		snippet, _ := io.ReadAll(io.LimitReader(resp.Body, 512))
		return "", 0, fmt.Errorf("token endpoint returned %d: %s", resp.StatusCode, strings.TrimSpace(string(snippet)))
	}
	var tr tokenResponse
	if err := json.NewDecoder(resp.Body).Decode(&tr); err != nil {
		return "", 0, fmt.Errorf("decode token response: %w", err)
	}
	if tr.AccessToken == "" || tr.ExpiresIn <= 0 {
		return "", 0, fmt.Errorf("token response missing access_token or expires_in")
	}
	return tr.AccessToken, time.Duration(tr.ExpiresIn) * time.Second, nil
}
