// Package marketingcloud is a minimal client for the Marketing Cloud REST
// endpoints the worker needs: data extension row upserts and journey entry
// events, authenticated with an OAuth2 client-credentials token.
package marketingcloud

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"
)

// Config holds the connection settings.
type Config struct {
	AuthURL      string
	RestURL      string
	ClientID     string
	ClientSecret string
	AccountID    string
}

// Row is one data extension row, addressed by its primary key values.
type Row struct {
	Keys   map[string]string `json:"keys"`
	Values map[string]any    `json:"values"`
}

// JourneyEntry injects a contact into a journey through its entry event.
type JourneyEntry struct {
	ContactKey         string         `json:"ContactKey"`
	EventDefinitionKey string         `json:"EventDefinitionKey"`
	Data               map[string]any `json:"Data"`
}

// APIError is a non-2xx response from the REST API.
type APIError struct {
	Op         string
	StatusCode int
	Body       string
}

func (e *APIError) Error() string {
	return fmt.Sprintf("%s: status %d: %s", e.Op, e.StatusCode, e.Body)
}

// Temporary reports whether retrying the same request may succeed.
func (e *APIError) Temporary() bool {
	return e.StatusCode == http.StatusRequestTimeout ||
		e.StatusCode == http.StatusTooManyRequests ||
		e.StatusCode >= 500
}

// IsRetryable classifies an error returned by the client. Server errors,
// throttling, network failures and token failures are retryable; other 4xx
// responses mean the request itself is wrong and retrying will not help.
func IsRetryable(err error) bool {
	if err == nil {
		return false
	}
	if errors.Is(err, context.Canceled) {
		return false
	}
	var apiErr *APIError
	if errors.As(err, &apiErr) {
		return apiErr.Temporary()
	}
	return true
}

// Client calls the Marketing Cloud REST API.
type Client struct {
	restURL string
	http    *http.Client
	tokens  *TokenSource
}

// NewClient returns a client. now may be nil, in which case time.Now is used.
func NewClient(cfg Config, httpClient *http.Client, now func() time.Time) *Client {
	if httpClient == nil {
		httpClient = http.DefaultClient
	}
	if now == nil {
		now = time.Now
	}
	return &Client{
		restURL: strings.TrimRight(cfg.RestURL, "/"),
		http:    httpClient,
		tokens: &TokenSource{
			authURL:      cfg.AuthURL,
			clientID:     cfg.ClientID,
			clientSecret: cfg.ClientSecret,
			accountID:    cfg.AccountID,
			http:         httpClient,
			now:          now,
			skew:         30 * time.Second,
		},
	}
}

// UpsertRows inserts or updates rows in the data extension with the given external key.
func (c *Client) UpsertRows(ctx context.Context, dataExtensionKey string, rows []Row) error {
	path := "/hub/v1/dataevents/" + url.PathEscape("key:"+dataExtensionKey) + "/rowset"
	return c.postJSON(ctx, "upsert data extension rows", path, rows)
}

// EnterJourney fires a journey entry event.
func (c *Client) EnterJourney(ctx context.Context, entry JourneyEntry) error {
	return c.postJSON(ctx, "fire journey entry event", "/interaction/v1/events", entry)
}

// postJSON sends body with a bearer token. A 401 means the cached token was
// revoked or expired early, so the token is dropped and the call is retried
// once with a fresh one before giving up.
func (c *Client) postJSON(ctx context.Context, op, path string, body any) error {
	data, err := json.Marshal(body)
	if err != nil {
		return fmt.Errorf("%s: encode body: %w", op, err)
	}
	for attempt := 0; ; attempt++ {
		token, err := c.tokens.Token(ctx)
		if err != nil {
			return err
		}
		status, respBody, err := c.do(ctx, path, token, data)
		if err != nil {
			return fmt.Errorf("%s: %w", op, err)
		}
		if status == http.StatusUnauthorized && attempt == 0 {
			c.tokens.Invalidate(token)
			continue
		}
		if status/100 != 2 {
			return &APIError{Op: op, StatusCode: status, Body: respBody}
		}
		return nil
	}
}

func (c *Client) do(ctx context.Context, path, token string, data []byte) (int, string, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.restURL+path, bytes.NewReader(data))
	if err != nil {
		return 0, "", err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+token)
	resp, err := c.http.Do(req)
	if err != nil {
		return 0, "", err
	}
	defer drain(resp.Body)
	snippet, _ := io.ReadAll(io.LimitReader(resp.Body, 512))
	return resp.StatusCode, strings.TrimSpace(string(snippet)), nil
}

func drain(body io.ReadCloser) {
	_, _ = io.Copy(io.Discard, io.LimitReader(body, 64<<10))
	_ = body.Close()
}
