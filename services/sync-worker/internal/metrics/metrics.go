// Package metrics exposes worker counters in the Prometheus text exposition
// format without pulling in a client library.
package metrics

import (
	"bufio"
	"fmt"
	"io"
	"net/http"
	"sync/atomic"
	"time"
)

// Registry holds the worker's counters. It is safe for concurrent use.
type Registry struct {
	processed   atomic.Int64
	failed      atomic.Int64
	duplicates  atomic.Int64
	lastSuccess atomic.Int64 // Unix seconds, 0 until the first success
	rows        atomic.Int64
	reconcile   atomic.Int64
}

// IncProcessed counts an event delivered to Marketing Cloud and records the time.
func (r *Registry) IncProcessed(at time.Time) {
	r.processed.Add(1)
	r.lastSuccess.Store(at.Unix())
}

// IncFailed counts an event whose delivery failed and was reported back.
func (r *Registry) IncFailed() { r.failed.Add(1) }

// IncDuplicate counts an event skipped because its idempotency key was already processed.
func (r *Registry) IncDuplicate() { r.duplicates.Add(1) }

// AddAudienceRows counts audience rows uploaded to a data extension.
func (r *Registry) AddAudienceRows(n int64) { r.rows.Add(n) }

// IncReconciliationFailure counts audiences whose row count in Marketing Cloud did not match the decision.
func (r *Registry) IncReconciliationFailure() { r.reconcile.Add(1) }

// Snapshot is a point-in-time copy of the counters.
type Snapshot struct {
	Processed              int64
	Failed                 int64
	Duplicates             int64
	LastSuccess            int64
	AudienceRows           int64
	ReconciliationFailures int64
}

// Snapshot returns the current counter values.
func (r *Registry) Snapshot() Snapshot {
	return Snapshot{
		Processed:              r.processed.Load(),
		Failed:                 r.failed.Load(),
		Duplicates:             r.duplicates.Load(),
		LastSuccess:            r.lastSuccess.Load(),
		AudienceRows:           r.rows.Load(),
		ReconciliationFailures: r.reconcile.Load(),
	}
}

// WriteText writes all metrics in the Prometheus text format (version 0.0.4).
func (r *Registry) WriteText(w io.Writer) error {
	s := r.Snapshot()
	bw := bufio.NewWriter(w)
	write := func(name, kind, help string, value int64) {
		fmt.Fprintf(bw, "# HELP %s %s\n", name, help)
		fmt.Fprintf(bw, "# TYPE %s %s\n", name, kind)
		fmt.Fprintf(bw, "%s %d\n", name, value)
	}
	write("events_processed_total", "counter", "Outbox events delivered to Marketing Cloud.", s.Processed)
	write("events_failed_total", "counter", "Outbox events whose delivery failed and was reported to offer-service.", s.Failed)
	write("events_duplicate_total", "counter", "Outbox events skipped because their idempotency key was already processed.", s.Duplicates)
	write("last_success_timestamp", "gauge", "Unix time in seconds of the last successful delivery, 0 if none.", s.LastSuccess)
	write("audience_rows_uploaded_total", "counter", "Audience rows upserted into Marketing Cloud data extensions.", s.AudienceRows)
	write("audience_reconciliation_failures_total", "counter", "Audiences whose row count in Marketing Cloud did not match the decision.", s.ReconciliationFailures)
	return bw.Flush()
}

// Handler serves the metrics over HTTP.
func (r *Registry) Handler() http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
		_ = r.WriteText(w)
	})
}
