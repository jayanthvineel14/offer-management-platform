// Package mockmc is an in-memory stand-in for the parts of the Marketing Cloud
// REST API the worker uses: the client-credentials token endpoint, data
// extension row upserts and journey entry events. It can be told to fail the
// next N API calls so retry and dead-letter paths can be exercised locally.
package mockmc

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"sort"
	"strings"
	"sync"
	"time"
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
	Rows           []Row          `json:"rows"`
	JourneyEntries []JourneyEntry `json:"journeyEntries"`
}

// Server is an http.Handler implementing the mock API.
type Server struct {
	cfg Config
	mux *http.ServeMux

	mu             sync.Mutex
	tokens         map[string]time.Time
	rows           map[string]Row
	entries        []JourneyEntry
	failRemaining  int
	failStatus     int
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
		cfg:        cfg,
		mux:        http.NewServeMux(),
		tokens:     make(map[string]time.Time),
		rows:       make(map[string]Row),
		failStatus: http.StatusServiceUnavailable,
	}
	s.mux.HandleFunc("POST /v2/token", s.handleToken)
	s.mux.HandleFunc("POST /hub/v1/dataevents/{key}/rowset", s.handleRowset)
	s.mux.HandleFunc("POST /interaction/v1/events", s.handleJourneyEvent)
	s.mux.HandleFunc("POST /admin/fail", s.handleAdminFail)
	s.mux.HandleFunc("POST /admin/expire-tokens", s.handleAdminExpire)
	s.mux.HandleFunc("GET /admin/state", s.handleAdminState)
	s.mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
	})
	return s
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) { s.mux.ServeHTTP(w, r) }

// FailNext makes the next n data API calls (rowset and journey events) fail
// with the given HTTP status.
func (s *Server) FailNext(n, status int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.failRemaining = n
	if status != 0 {
		s.failStatus = status
	}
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
	return State{
		TokenRequests:  s.tokenRequests,
		APIRequests:    s.apiRequests,
		FailedRequests: s.failedRequests,
		FailRemaining:  s.failRemaining,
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

// beginAPICall authenticates the request and applies failure injection.
// It returns false after writing an error response. Callers must hold s.mu.
func (s *Server) beginAPICall(w http.ResponseWriter, r *http.Request) bool {
	s.apiRequests++
	token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	expiry, known := s.tokens[token]
	if !ok || !known || !s.cfg.Now().Before(expiry) {
		writeJSON(w, http.StatusUnauthorized, map[string]any{"message": "Not Authorized", "errorcode": 0})
		return false
	}
	if s.failRemaining > 0 {
		s.failRemaining--
		s.failedRequests++
		writeJSON(w, s.failStatus, map[string]any{"message": "injected failure"})
		return false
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
	if !s.beginAPICall(w, r) {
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
		// json.Marshal sorts map keys, so this is a stable identity for the row.
		id, _ := json.Marshal(item.Keys)
		s.rows[deKey+"|"+string(id)] = Row{DataExtension: deKey, Keys: item.Keys, Values: item.Values}
	}
	writeJSON(w, http.StatusOK, items)
}

func (s *Server) handleJourneyEvent(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if !s.beginAPICall(w, r) {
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
		Count  int `json:"count"`
		Status int `json:"status"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil || req.Count < 0 || (req.Status != 0 && (req.Status < 400 || req.Status > 599)) {
		writeJSON(w, http.StatusBadRequest, map[string]string{"message": `expected {"count": n, "status": 4xx or 5xx}`})
		return
	}
	s.FailNext(req.Count, req.Status)
	writeJSON(w, http.StatusOK, s.State())
}

func (s *Server) handleAdminExpire(w http.ResponseWriter, _ *http.Request) {
	s.ExpireTokens()
	w.WriteHeader(http.StatusNoContent)
}

func (s *Server) handleAdminState(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, s.State())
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
