// Package marketingcloud is a minimal client for the Marketing Cloud REST
// endpoints the worker needs: data extension row upserts and counts, and
// journey entry events, authenticated with an OAuth2 client-credentials token.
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
	"sort"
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

// UpsertRows inserts or updates rows in the data extension with the given
// external key. Rows are addressed by their primary key values, so sending the
// same rows again overwrites them instead of adding duplicates.
func (c *Client) UpsertRows(ctx context.Context, dataExtensionKey string, rows []Row) error {
	path := "/hub/v1/dataevents/" + url.PathEscape("key:"+dataExtensionKey) + "/rowset"
	return c.call(ctx, "upsert data extension rows", http.MethodPost, path, rows, nil)
}

// EnterJourney fires a journey entry event.
func (c *Client) EnterJourney(ctx context.Context, entry JourneyEntry) error {
	return c.call(ctx, "fire journey entry event", http.MethodPost, "/interaction/v1/events", entry, nil)
}

// CountRows returns how many rows of the data extension match every field in
// filter, using the custom object data API's $filter syntax
// ("Field eq 'value' and ...").
func (c *Client) CountRows(ctx context.Context, dataExtensionKey string, filter map[string]string) (int64, error) {
	fields := make([]string, 0, len(filter))
	for field := range filter {
		fields = append(fields, field)
	}
	sort.Strings(fields)
	clauses := make([]string, 0, len(fields))
	for _, field := range fields {
		clauses = append(clauses, field+" eq '"+strings.ReplaceAll(filter[field], "'", "''")+"'")
	}
	query := url.Values{"$filter": {strings.Join(clauses, " and ")}, "$pageSize": {"1"}}
	path := "/data/v1/customobjectdata/key/" + url.PathEscape(dataExtensionKey) + "/rowset?" + query.Encode()
	var page struct {
		Count *int64 `json:"count"`
	}
	if err := c.call(ctx, "count data extension rows", http.MethodGet, path, nil, &page); err != nil {
		return 0, err
	}
	if page.Count == nil {
		return 0, fmt.Errorf("count data extension rows: response has no count")
	}
	return *page.Count, nil
}

// call sends a request with a bearer token and decodes a JSON response into
// out when out is not nil. A 401 means the cached token was revoked or
// expired early, so the token is dropped and the call is retried once with a
// fresh one before giving up.
func (c *Client) call(ctx context.Context, op, method, path string, body, out any) error {
	var data []byte
	if body != nil {
		var err error
		if data, err = json.Marshal(body); err != nil {
			return fmt.Errorf("%s: encode body: %w", op, err)
		}
	}
	for attempt := 0; ; attempt++ {
		token, err := c.tokens.Token(ctx)
		if err != nil {
			return err
		}
		status, respBody, err := c.do(ctx, method, path, token, data)
		if err != nil {
			return fmt.Errorf("%s: %w", op, err)
		}
		if status == http.StatusUnauthorized && attempt == 0 {
			c.tokens.Invalidate(token)
			continue
		}
		if status/100 != 2 {
			return &APIError{Op: op, StatusCode: status, Body: snippet(respBody)}
		}
		if out != nil {
			if err := json.Unmarshal(respBody, out); err != nil {
				return fmt.Errorf("%s: decode response: %w", op, err)
			}
		}
		return nil
	}
}

func (c *Client) do(ctx context.Context, method, path, token string, data []byte) (int, []byte, error) {
	var body io.Reader
	if data != nil {
		body = bytes.NewReader(data)
	}
	req, err := http.NewRequestWithContext(ctx, method, c.restURL+path, body)
	if err != nil {
		return 0, nil, err
	}
	if data != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	req.Header.Set("Authorization", "Bearer "+token)
	resp, err := c.http.Do(req)
	if err != nil {
		return 0, nil, err
	}
	defer drain(resp.Body)
	respBody, err := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	if err != nil {
		return 0, nil, err
	}
	return resp.StatusCode, respBody, nil
}

func snippet(body []byte) string {
	if len(body) > 512 {
		body = body[:512]
	}
	return strings.TrimSpace(string(body))
}

func drain(body io.ReadCloser) {
	_, _ = io.Copy(io.Discard, io.LimitReader(body, 64<<10))
	_ = body.Close()
}
