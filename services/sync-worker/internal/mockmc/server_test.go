package mockmc

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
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

func get(t *testing.T, url, token string) *http.Response {
	t.Helper()
	req, err := http.NewRequest(http.MethodGet, url, nil)
	if err != nil {
		t.Fatal(err)
	}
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

func audienceRows(run string, keys ...string) []map[string]any {
	rows := make([]map[string]any, 0, len(keys))
	for _, k := range keys {
		rows = append(rows, map[string]any{
			"keys":   map[string]any{"RunId": run, "OfferId": "o1", "Channel": "EMAIL", "CustomerKey": k},
			"values": map[string]any{"IsSeed": strings.HasPrefix(k, "seed")},
		})
	}
	return rows
}

func TestCountsRowsMatchingAFilter(t *testing.T) {
	_, srv := newTestServer(t, nil)
	token := fetchToken(t, srv.URL)
	post(t, srv.URL+"/hub/v1/dataevents/key:AUD/rowset", token, audienceRows("r1", "a", "b", "seed-1"))
	post(t, srv.URL+"/hub/v1/dataevents/key:AUD/rowset", token, audienceRows("r2", "a"))

	count := func(filter string) int {
		resp := get(t, srv.URL+"/data/v1/customobjectdata/key/AUD/rowset?$filter="+url.QueryEscape(filter), token)
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("status = %d for %q", resp.StatusCode, filter)
		}
		var body struct {
			Count int `json:"count"`
		}
		if err := json.NewDecoder(resp.Body).Decode(&body); err != nil {
			t.Fatal(err)
		}
		return body.Count
	}
	if got := count("RunId eq 'r1' and Channel eq 'EMAIL'"); got != 3 {
		t.Fatalf("r1 count = %d, want 3", got)
	}
	if got := count("RunId eq 'r2'"); got != 1 {
		t.Fatalf("r2 count = %d, want 1", got)
	}
	if got := count(""); got != 4 {
		t.Fatalf("unfiltered count = %d, want 4", got)
	}
	resp := get(t, srv.URL+"/data/v1/customobjectdata/key/AUD/rowset?$filter="+url.QueryEscape("RunId > 'r1'"), token)
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("unsupported filter: status = %d, want 400", resp.StatusCode)
	}
}

func TestFailuresCanTargetOneOperationAndRowsCanBeDropped(t *testing.T) {
	mc, srv := newTestServer(t, nil)
	token := fetchToken(t, srv.URL)
	if resp := post(t, srv.URL+"/admin/fail", "", map[string]any{"count": 1, "status": 500, "operation": "journey"}); resp.StatusCode != http.StatusOK {
		t.Fatalf("admin fail status = %d", resp.StatusCode)
	}
	if resp := post(t, srv.URL+"/admin/fail", "", map[string]any{"count": 1, "operation": "everything"}); resp.StatusCode != http.StatusBadRequest {
		t.Fatalf("unknown operation accepted: %d", resp.StatusCode)
	}
	if resp := post(t, srv.URL+"/hub/v1/dataevents/key:AUD/rowset", token, audienceRows("r1", "a")); resp.StatusCode != http.StatusOK {
		t.Fatalf("rowset should not be affected: %d", resp.StatusCode)
	}
	entry := map[string]any{"ContactKey": "c1", "EventDefinitionKey": "evt"}
	if resp := post(t, srv.URL+"/interaction/v1/events", token, entry); resp.StatusCode != http.StatusInternalServerError {
		t.Fatalf("journey status = %d, want 500", resp.StatusCode)
	}

	if resp := post(t, srv.URL+"/admin/drop-rows", "", map[string]int{"count": 2}); resp.StatusCode != http.StatusOK {
		t.Fatalf("drop-rows status = %d", resp.StatusCode)
	}
	post(t, srv.URL+"/hub/v1/dataevents/key:AUD/rowset", token, audienceRows("r1", "b", "c", "d"))
	st := mc.State()
	if st.DroppedRows != 2 || st.RowCounts["AUD"] != 2 {
		t.Fatalf("dropped = %d, stored = %d; want 2 and 2", st.DroppedRows, st.RowCounts["AUD"])
	}

	resp := get(t, srv.URL+"/admin/state?rows=none", "")
	var summary map[string]any
	if err := json.NewDecoder(resp.Body).Decode(&summary); err != nil {
		t.Fatal(err)
	}
	if _, ok := summary["rows"]; ok {
		t.Fatal("rows=none still returned rows")
	}

	resp = get(t, srv.URL+"/admin/audience?runId=r1&offerId=o1&channel=EMAIL", "")
	var audience struct {
		CustomerKeys []string `json:"customerKeys"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&audience); err != nil {
		t.Fatal(err)
	}
	if strings.Join(audience.CustomerKeys, ",") != "a,d" {
		t.Fatalf("audience keys = %v, want [a d]", audience.CustomerKeys)
	}
}
