// Package mockmc is an in-memory stand-in for the parts of the Marketing Cloud
// REST API the worker uses: the client-credentials token endpoint, data
// extension row upserts and counts, and journey entry events. Failures can be
// injected per operation (fail the next N calls with a status, or accept rows
// without storing them) so retry, dead-letter and reconciliation paths can be
// exercised locally.
package mockmc

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Operations that failures can be injected into.
const (
	OpAny     = "any"
	OpRowset  = "rowset"
	OpJourney = "journey"
	OpCount   = "count"
)

// Config configures the mock server.
type Config struct {
	ClientID     string
	ClientSecret string
	// TokenTTL is the lifetime of issued access tokens.
	TokenTTL time.Duration
	// Now returns the current time. Defaults to time.Now.
	Now func() time.Time
}

// Row is a data extension row as received in a rowset upsert.
type Row struct {
	DataExtension string         `json:"dataExtension"`
	Keys          map[string]any `json:"keys"`
	Values        map[string]any `json:"values"`
}

// JourneyEntry is a journey entry event as received by /interaction/v1/events.
type JourneyEntry struct {
	ContactKey         string         `json:"ContactKey"`
	EventDefinitionKey string         `json:"EventDefinitionKey"`
	Data               map[string]any `json:"Data"`
}

// State is a snapshot of what the server has received.
type State struct {
	TokenRequests  int            `json:"tokenRequests"`
	APIRequests    int            `json:"apiRequests"`
	FailedRequests int            `json:"failedRequests"`
	FailRemaining  int            `json:"failRemaining"`
	DroppedRows    int            `json:"droppedRows"`
	RowCounts      map[string]int `json:"rowCounts"`
	Rows           []Row          `json:"rows,omitempty"`
	JourneyEntries []JourneyEntry `json:"journeyEntries"`
}

type injection struct {
	remaining int
	status    int
}

// Server is an http.Handler implementing the mock API.
type Server struct {
	cfg Config
	mux *http.ServeMux

	mu             sync.Mutex
	tokens         map[string]time.Time
	rows           map[string]Row
	entries        []JourneyEntry
	failures       map[string]*injection
	dropRows       int
	droppedRows    int
	tokenRequests  int
	apiRequests    int
	failedRequests int
}

// New returns a mock server.
func New(cfg Config) *Server {
	if cfg.TokenTTL <= 0 {
		cfg.TokenTTL = 20 * time.Minute
	}
	if cfg.Now == nil {
		cfg.Now = time.Now
	}
	s := &Server{
		cfg:      cfg,
		mux:      http.NewServeMux(),
		tokens:   make(map[string]time.Time),
		rows:     make(map[string]Row),
		failures: make(map[string]*injection),
	}
	s.mux.HandleFunc("POST /v2/token", s.handleToken)
	s.mux.HandleFunc("POST /hub/v1/dataevents/{key}/rowset", s.handleRowset)
	s.mux.HandleFunc("GET /data/v1/customobjectdata/key/{key}/rowset", s.handleCount)
	s.mux.HandleFunc("POST /interaction/v1/events", s.handleJourneyEvent)
	s.mux.HandleFunc("POST /admin/fail", s.handleAdminFail)
	s.mux.HandleFunc("POST /admin/drop-rows", s.handleAdminDropRows)
	s.mux.HandleFunc("GET /admin/audience", s.handleAdminAudience)
	s.mux.HandleFunc("POST /admin/expire-tokens", s.handleAdminExpire)
	s.mux.HandleFunc("GET /admin/state", s.handleAdminState)
	s.mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
	})
	return s
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) { s.mux.ServeHTTP(w, r) }

// FailNext makes the next n data API calls of any kind fail with the given
// HTTP status (503 when status is 0).
func (s *Server) FailNext(n, status int) {
	s.FailOperation(OpAny, n, status)
}

// FailOperation makes the next n calls of one operation (rowset, journey or
// count) fail with the given HTTP status (503 when status is 0).
func (s *Server) FailOperation(op string, n, status int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if status == 0 {
		status = http.StatusServiceUnavailable
	}
	s.failures[op] = &injection{remaining: n, status: status}
}

// DropRows makes the server accept the next n upserted rows without storing
// them, the silent loss a reconciliation check has to catch.
func (s *Server) DropRows(n int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.dropRows = n
}

// ExpireTokens invalidates every issued token, as if they had all expired.
func (s *Server) ExpireTokens() {
	s.mu.Lock()
	defer s.mu.Unlock()
	clear(s.tokens)
}

// State returns a snapshot of the received data.
func (s *Server) State() State {
	s.mu.Lock()
	defer s.mu.Unlock()
	keys := make([]string, 0, len(s.rows))
	for k := range s.rows {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	rows := make([]Row, 0, len(keys))
	for _, k := range keys {
		rows = append(rows, s.rows[k])
	}
	counts := make(map[string]int)
	for _, r := range rows {
		counts[r.DataExtension]++
	}
	failRemaining := 0
	for _, f := range s.failures {
		failRemaining += f.remaining
	}
	return State{
		TokenRequests:  s.tokenRequests,
		APIRequests:    s.apiRequests,
		FailedRequests: s.failedRequests,
		FailRemaining:  failRemaining,
		DroppedRows:    s.droppedRows,
		RowCounts:      counts,
		Rows:           rows,
		JourneyEntries: append([]JourneyEntry(nil), s.entries...),
	}
}

type tokenRequest struct {
	GrantType    string `json:"grant_type"`
	ClientID     string `json:"client_id"`
	ClientSecret string `json:"client_secret"`
	AccountID    string `json:"account_id,omitempty"`
}

func (s *Server) handleToken(w http.ResponseWriter, r *http.Request) {
	var req tokenRequest
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "invalid_request"})
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.tokenRequests++
	if req.GrantType != "client_credentials" {
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "unsupported_grant_type"})
		return
	}
	if req.ClientID != s.cfg.ClientID || req.ClientSecret != s.cfg.ClientSecret {
		writeJSON(w, http.StatusUnauthorized, map[string]string{"error": "invalid_client"})
		return
	}
	token := randomID()
	s.tokens[token] = s.cfg.Now().Add(s.cfg.TokenTTL)
	writeJSON(w, http.StatusOK, map[string]any{
		"access_token":      token,
		"token_type":        "Bearer",
		"expires_in":        int(s.cfg.TokenTTL / time.Second),
		"scope":             "data_extensions_write journeys_execute",
		"rest_instance_url": "http://" + r.Host + "/",
	})
}

// beginAPICall authenticates the request and applies failure injection for
// the operation. It returns false after writing an error response. Callers
// must hold s.mu.
func (s *Server) beginAPICall(w http.ResponseWriter, r *http.Request, op string) bool {
	s.apiRequests++
	token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	expiry, known := s.tokens[token]
	if !ok || !known || !s.cfg.Now().Before(expiry) {
		writeJSON(w, http.StatusUnauthorized, map[string]any{"message": "Not Authorized", "errorcode": 0})
		return false
	}
	for _, key := range []string{op, OpAny} {
		if f := s.failures[key]; f != nil && f.remaining > 0 {
			f.remaining--
			s.failedRequests++
			writeJSON(w, f.status, map[string]any{"message": "injected failure"})
			return false
		}
	}
	return true
}

type rowsetItem struct {
	Keys   map[string]any `json:"keys"`
	Values map[string]any `json:"values"`
}

func (s *Server) handleRowset(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.beginAPICall(w, r, OpRowset) {
		return
	}
	deKey, ok := strings.CutPrefix(r.PathValue("key"), "key:")
	if !ok || deKey == "" {
		writeJSON(w, http.StatusBadRequest, map[string]string{"message": "data extension must be addressed as key:{externalKey}"})
		return
	}
	var items []rowsetItem
	if err := json.NewDecoder(r.Body).Decode(&items); err != nil || len(items) == 0 {
		writeJSON(w, http.StatusBadRequest, map[string]string{"message": "body must be a non-empty array of rows"})
		return
	}
	for _, item := range items {
		if len(item.Keys) == 0 {
			writeJSON(w, http.StatusBadRequest, map[string]string{"message": "every row needs primary key values"})
			return
		}
	}
	for _, item := range items {
		if s.dropRows > 0 {
			s.dropRows--
			s.droppedRows++
			continue
		}
		// json.Marshal sorts map keys, so this is a stable identity for the row.
		id, _ := json.Marshal(item.Keys)
		s.rows[deKey+"|"+string(id)] = Row{DataExtension: deKey, Keys: item.Keys, Values: item.Values}
	}
	writeJSON(w, http.StatusOK, items)
}

// handleCount answers GET .../rowset?$filter=Field eq 'value' and ... with
// the number of matching rows. Fields are looked up in keys, then values.
func (s *Server) handleCount(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.beginAPICall(w, r, OpCount) {
		return
	}
	filter, err := parseFilter(r.URL.Query().Get("$filter"))
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]string{"message": err.Error()})
		return
	}
	deKey := r.PathValue("key")
	count := 0
	for _, row := range s.rows {
		if row.DataExtension == deKey && matches(row, filter) {
			count++
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"count": count, "page": 1, "pageSize": 0, "items": []any{}})
}

func parseFilter(expr string) (map[string]string, error) {
	filter := make(map[string]string)
	if strings.TrimSpace(expr) == "" {
		return filter, nil
	}
	for _, clause := range strings.Split(expr, " and ") {
		field, value, ok := strings.Cut(strings.TrimSpace(clause), " eq ")
		if !ok || len(value) < 2 || value[0] != '\'' || value[len(value)-1] != '\'' {
			return nil, fmt.Errorf("unsupported $filter clause %q; use Field eq 'value'", clause)
		}
		filter[strings.TrimSpace(field)] = strings.ReplaceAll(value[1:len(value)-1], "''", "'")
	}
	return filter, nil
}

func matches(row Row, filter map[string]string) bool {
	for field, want := range filter {
		got, ok := row.Keys[field]
		if !ok {
			got, ok = row.Values[field]
		}
		if !ok || fmt.Sprint(got) != want {
			return false
		}
	}
	return true
}

func (s *Server) handleJourneyEvent(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.beginAPICall(w, r, OpJourney) {
		return
	}
	var entry JourneyEntry
	if err := json.NewDecoder(r.Body).Decode(&entry); err != nil || entry.ContactKey == "" || entry.EventDefinitionKey == "" {
		writeJSON(w, http.StatusBadRequest, map[string]string{"message": "ContactKey and EventDefinitionKey are required"})
		return
	}
	s.entries = append(s.entries, entry)
	writeJSON(w, http.StatusCreated, map[string]string{"eventInstanceId": randomID()})
}

func (s *Server) handleAdminFail(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Count     int    `json:"count"`
		Status    int    `json:"status"`
		Operation string `json:"operation"`
	}
	err := json.NewDecoder(r.Body).Decode(&req)
	if req.Operation == "" {
		req.Operation = OpAny
	}
	validOp := req.Operation == OpAny || req.Operation == OpRowset || req.Operation == OpJourney || req.Operation == OpCount
	if err != nil || req.Count < 0 || (req.Status != 0 && (req.Status < 400 || req.Status > 599)) || !validOp {
		writeJSON(w, http.StatusBadRequest, map[string]string{
			"message": `expected {"count": n, "status": 4xx or 5xx, "operation": "any", "rowset", "journey" or "count"}`,
		})
		return
	}
	s.FailOperation(req.Operation, req.Count, req.Status)
	writeJSON(w, http.StatusOK, s.summary())
}

func (s *Server) handleAdminDropRows(w http.ResponseWriter, r *http.Request) {
	var req struct {
		Count int `json:"count"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || req.Count < 0 {
		writeJSON(w, http.StatusBadRequest, map[string]string{"message": `expected {"count": n}`})
		return
	}
	s.DropRows(req.Count)
	writeJSON(w, http.StatusOK, s.summary())
}

// handleAdminAudience lists customer keys stored for one delivered audience
// (seed rows excluded), so demos can report responses for real recipients.
func (s *Server) handleAdminAudience(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	limit, err := strconv.Atoi(q.Get("limit"))
	if err != nil || limit <= 0 || limit > 1000 {
		limit = 100
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	keys := make([]string, 0)
	for _, row := range s.rows {
		if fmt.Sprint(row.Keys["RunId"]) != q.Get("runId") || fmt.Sprint(row.Keys["OfferId"]) != q.Get("offerId") ||
			fmt.Sprint(row.Keys["Channel"]) != q.Get("channel") || row.Values["IsSeed"] == true {
			continue
		}
		keys = append(keys, fmt.Sprint(row.Keys["CustomerKey"]))
	}
	sort.Strings(keys)
	if len(keys) > limit {
		keys = keys[:limit]
	}
	writeJSON(w, http.StatusOK, map[string]any{"customerKeys": keys})
}

func (s *Server) handleAdminExpire(w http.ResponseWriter, _ *http.Request) {
	s.ExpireTokens()
	w.WriteHeader(http.StatusNoContent)
}

// handleAdminState returns the full state; ?rows=none leaves out the rows,
// which can run to many thousands once audiences are delivered.
func (s *Server) handleAdminState(w http.ResponseWriter, r *http.Request) {
	if r.URL.Query().Get("rows") == "none" {
		writeJSON(w, http.StatusOK, s.summary())
		return
	}
	writeJSON(w, http.StatusOK, s.State())
}

func (s *Server) summary() State {
	st := s.State()
	st.Rows = nil
	return st
}

func writeJSON(w http.ResponseWriter, status int, body any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(body)
}

func randomID() string {
	b := make([]byte, 16)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}
