// Package outbox is a small client for offer-service's internal outbox relay API.
package outbox

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// Event is a pending outbox row as returned by GET /internal/outbox.
type Event struct {
	EventID        string          `json:"eventId"`
	EventType      string          `json:"eventType"`
	OfferID        string          `json:"offerId"`
	OfferVersion   int             `json:"offerVersion"`
	IdempotencyKey string          `json:"idempotencyKey"`
	Attempts       int             `json:"attempts"`
	RequestID      string          `json:"requestId,omitempty"`
	Payload        json.RawMessage `json:"payload"`
	CreatedAt      time.Time       `json:"createdAt"`
}

// Failure is the body of POST /internal/outbox/{eventId}/fail.
type Failure struct {
	Reason string `json:"reason"`
	// Attempts is the total number of delivery attempts made for the event so far.
	Attempts int `json:"attempts"`
	// Permanent asks offer-service to dead-letter the event immediately
	// because retrying cannot succeed (for example a rejected payload).
	Permanent bool `json:"permanent"`
}

// Ack is the optional body of POST /internal/outbox/{eventId}/ack. Audience
// deliveries report how many rows Marketing Cloud holds, so offer-service can
// check them against what was decided.
type Ack struct {
	AcceptedRows *int64 `json:"acceptedRows,omitempty"`
}

// Client talks to offer-service.
type Client struct {
	baseURL string
	http    *http.Client
}

// NewClient returns a client for the offer-service at baseURL.
func NewClient(baseURL string, httpClient *http.Client) *Client {
	if httpClient == nil {
		httpClient = http.DefaultClient
	}
	return &Client{baseURL: strings.TrimRight(baseURL, "/"), http: httpClient}
}

// Pending returns up to limit pending events, oldest first.
func (c *Client) Pending(ctx context.Context, limit int) ([]Event, error) {
	u := c.baseURL + "/internal/outbox?limit=" + strconv.Itoa(limit)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	resp, err := c.http.Do(req)
	if err != nil {
		return nil, fmt.Errorf("fetch outbox: %w", err)
	}
	defer drain(resp.Body)
	if resp.StatusCode != http.StatusOK {
		return nil, statusError("fetch outbox", resp)
	}
	var events []Event
	if err := json.NewDecoder(resp.Body).Decode(&events); err != nil {
		return nil, fmt.Errorf("decode outbox: %w", err)
	}
	return events, nil
}

// Ack marks the event as delivered. offer-service treats repeated acks as no-ops.
// A body is sent only when the ack carries accepted rows.
func (c *Client) Ack(ctx context.Context, eventID string, ack Ack) error {
	if ack.AcceptedRows == nil {
		return c.post(ctx, "ack", eventID, nil)
	}
	return c.post(ctx, "ack", eventID, ack)
}

// Fail reports a failed delivery. offer-service dead-letters the event once
// the attempt limit is reached or when the failure is permanent.
func (c *Client) Fail(ctx context.Context, eventID string, f Failure) error {
	return c.post(ctx, "fail", eventID, f)
}

func (c *Client) post(ctx context.Context, action, eventID string, body any) error {
	u := c.baseURL + "/internal/outbox/" + url.PathEscape(eventID) + "/" + action
	var reader io.Reader
	if body != nil {
		data, err := json.Marshal(body)
		if err != nil {
			return err
		}
		reader = bytes.NewReader(data)
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, u, reader)
	if err != nil {
		return err
	}
	if body != nil {
		req.Header.Set("Content-Type", "application/json")
	}
	resp, err := c.http.Do(req)
	if err != nil {
		return fmt.Errorf("%s event %s: %w", action, eventID, err)
	}
	defer drain(resp.Body)
	if resp.StatusCode/100 != 2 {
		return statusError(action+" event "+eventID, resp)
	}
	return nil
}

func statusError(op string, resp *http.Response) error {
	snippet, _ := io.ReadAll(io.LimitReader(resp.Body, 512))
	return fmt.Errorf("%s: unexpected status %d: %s", op, resp.StatusCode, strings.TrimSpace(string(snippet)))
}

func drain(body io.ReadCloser) {
	_, _ = io.Copy(io.Discard, io.LimitReader(body, 64<<10))
	_ = body.Close()
}
