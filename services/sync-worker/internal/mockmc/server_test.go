package mockmc

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func newTestServer(t *testing.T, now func() time.Time) (*Server, *httptest.Server) {
	t.Helper()
	mc := New(Config{ClientID: "id", ClientSecret: "secret", TokenTTL: time.Minute, Now: now})
	srv := httptest.NewServer(mc)
	t.Cleanup(srv.Close)
	return mc, srv
}

func post(t *testing.T, url, token string, body any) *http.Response {
	t.Helper()
	data, err := json.Marshal(body)
	if err != nil {
		t.Fatal(err)
	}
	req, err := http.NewRequest(http.MethodPost, url, bytes.NewReader(data))
	if err != nil {
		t.Fatal(err)
	}
	req.Header.Set("Content-Type", "application/json")
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = resp.Body.Close() })
	return resp
}

func fetchToken(t *testing.T, base string) string {
	t.Helper()
	resp := post(t, base+"/v2/token", "", map[string]string{
		"grant_type": "client_credentials", "client_id": "id", "client_secret": "secret",
	})
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("token status = %d", resp.StatusCode)
	}
	var body struct {
		AccessToken string `json:"access_token"`
		ExpiresIn   int    `json:"expires_in"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&body); err != nil {
		t.Fatal(err)
	}
	if body.AccessToken == "" || body.ExpiresIn != 60 {
		t.Fatalf("unexpected token response %+v", body)
	}
	return body.AccessToken
}

func TestRejectsWrongClientCredentials(t *testing.T) {
	_, srv := newTestServer(t, nil)
	resp := post(t, srv.URL+"/v2/token", "", map[string]string{
		"grant_type": "client_credentials", "client_id": "id", "client_secret": "wrong",
	})
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("status = %d, want 401", resp.StatusCode)
	}
}

func TestRowsetRequiresValidToken(t *testing.T) {
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	mc, srv := newTestServer(t, func() time.Time { return now })
	rows := []map[string]any{{"keys": map[string]any{"OfferId": "o1"}, "values": map[string]any{"Name": "A"}}}

	if resp := post(t, srv.URL+"/hub/v1/dataevents/key:OFFERS/rowset", "", rows); resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("no token: status = %d, want 401", resp.StatusCode)
	}

	token := fetchToken(t, srv.URL)
	if resp := post(t, srv.URL+"/hub/v1/dataevents/key:OFFERS/rowset", token, rows); resp.StatusCode != http.StatusOK {
		t.Fatalf("valid token: status = %d, want 200", resp.StatusCode)
	}
	// Upserting the same key again replaces the row instead of adding one.
	if resp := post(t, srv.URL+"/hub/v1/dataevents/key:OFFERS/rowset", token, rows); resp.StatusCode != http.StatusOK {
		t.Fatalf("second upsert: status = %d", resp.StatusCode)
	}
	if got := len(mc.State().Rows); got != 1 {
		t.Fatalf("rows = %d, want 1", got)
	}

	now = now.Add(2 * time.Minute)
	if resp := post(t, srv.URL+"/hub/v1/dataevents/key:OFFERS/rowset", token, rows); resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expired token: status = %d, want 401", resp.StatusCode)
	}
}

func TestFailNextInjectsFailures(t *testing.T) {
	mc, srv := newTestServer(t, nil)
	token := fetchToken(t, srv.URL)
	mc.FailNext(2, http.StatusBadGateway)
	entry := map[string]any{"ContactKey": "c1", "EventDefinitionKey": "evt", "Data": map[string]any{}}

	for i := range 2 {
		if resp := post(t, srv.URL+"/interaction/v1/events", token, entry); resp.StatusCode != http.StatusBadGateway {
			t.Fatalf("call %d: status = %d, want 502", i+1, resp.StatusCode)
		}
	}
	if resp := post(t, srv.URL+"/interaction/v1/events", token, entry); resp.StatusCode != http.StatusCreated {
		t.Fatalf("third call: status = %d, want 201", resp.StatusCode)
	}
	st := mc.State()
	if st.FailedRequests != 2 || len(st.JourneyEntries) != 1 || st.APIRequests != 3 {
		t.Fatalf("unexpected state %+v", st)
	}
}

func TestAdminEndpoints(t *testing.T) {
	mc, srv := newTestServer(t, nil)
	if resp := post(t, srv.URL+"/admin/fail", "", map[string]int{"count": 3, "status": 500}); resp.StatusCode != http.StatusOK {
		t.Fatalf("admin fail status = %d", resp.StatusCode)
	}
	if got := mc.State().FailRemaining; got != 3 {
		t.Fatalf("failRemaining = %d, want 3", got)
	}
	if resp := post(t, srv.URL+"/admin/fail", "", map[string]int{"count": 1, "status": 200}); resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("invalid status accepted: %d", resp.StatusCode)
	}

	token := fetchToken(t, srv.URL)
	if resp := post(t, srv.URL+"/admin/expire-tokens", "", map[string]string{}); resp.StatusCode != http.StatusNoContent {
		t.Fatalf("expire status = %d", resp.StatusCode)
	}
	entry := map[string]any{"ContactKey": "c1", "EventDefinitionKey": "evt"}
	if resp := post(t, srv.URL+"/interaction/v1/events", token, entry); resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expired token accepted: %d", resp.StatusCode)
	}
}
