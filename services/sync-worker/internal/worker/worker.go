// Package worker relays offer events from the offer-service outbox to
// Marketing Cloud.
package worker

import (
	"context"
	"errors"
	"log/slog"
	"time"

	"github.com/jayanthvineel14/offer-publishing-platform/services/sync-worker/internal/metrics"
	"github.com/jayanthvineel14/offer-publishing-platform/services/sync-worker/internal/outbox"
	"github.com/jayanthvineel14/offer-publishing-platform/services/sync-worker/internal/retry"
)

// OutboxAPI is the part of offer-service the worker depends on.
type OutboxAPI interface {
	Pending(ctx context.Context, limit int) ([]outbox.Event, error)
	Ack(ctx context.Context, eventID string) error
	Fail(ctx context.Context, eventID string, f outbox.Failure) error
}

// Publisher delivers one event downstream.
type Publisher interface {
	Publish(ctx context.Context, ev outbox.Event) error
}

// Store records idempotency keys of delivered events.
type Store interface {
	Seen(key string) bool
	MarkProcessed(key string, at time.Time) error
}

// Worker polls the outbox and delivers events one at a time, oldest first.
type Worker struct {
	Outbox       OutboxAPI
	Publisher    Publisher
	Store        Store
	Metrics      *metrics.Registry
	Backoff      retry.Backoff
	MaxAttempts  int
	BatchSize    int
	PollInterval time.Duration
	// ReportTimeout bounds each ack or fail call. Those calls run on a
	// context detached from shutdown, so an event that was delivered just
	// before SIGTERM is still acknowledged.
	ReportTimeout time.Duration
	Logger        *slog.Logger
	Now           func() time.Time
}

// Run polls until ctx is cancelled. A full batch is followed immediately by
// another poll so a backlog drains without waiting for the next tick.
func (w *Worker) Run(ctx context.Context) error {
	if w.PollInterval <= 0 {
		return errors.New("worker: PollInterval must be positive")
	}
	ticker := time.NewTicker(w.PollInterval)
	defer ticker.Stop()
	for {
		n, err := w.RunOnce(ctx)
		if ctx.Err() != nil {
			return nil
		}
		if err != nil {
			w.logger().Warn("outbox poll failed", "error", err.Error())
		} else if n >= w.batchSize() {
			continue
		}
		select {
		case <-ctx.Done():
			return nil
		case <-ticker.C:
		}
	}
}

// RunOnce fetches one batch and handles each event. It returns the number of
// events fetched.
func (w *Worker) RunOnce(ctx context.Context) (int, error) {
	events, err := w.Outbox.Pending(ctx, w.batchSize())
	if err != nil {
		return 0, err
	}
	for _, ev := range events {
		if ctx.Err() != nil {
			break
		}
		w.handle(ctx, ev)
	}
	return len(events), nil
}

func (w *Worker) handle(ctx context.Context, ev outbox.Event) {
	log := w.logger().With(
		"event_id", ev.EventID,
		"offer_id", ev.OfferID,
		"offer_version", ev.OfferVersion,
		"idempotency_key", ev.IdempotencyKey,
		"request_id", ev.RequestID,
	)
	if ev.IdempotencyKey == "" {
		w.Metrics.IncFailed()
		w.fail(ctx, log, ev, outbox.Failure{Reason: "event has no idempotency key", Attempts: ev.Attempts, Permanent: true})
		return
	}
	if w.Store.Seen(ev.IdempotencyKey) {
		// Delivered before but the ack was lost (or the worker stopped
		// before sending it). Acknowledge again without resending.
		w.Metrics.IncDuplicate()
		log.Info("event already delivered; acknowledging without resending")
		w.ack(ctx, log, ev)
		return
	}

	attempts, err := w.deliver(ctx, log, ev)
	if err != nil {
		if ctx.Err() != nil {
			log.Info("delivery interrupted by shutdown; event stays pending", "attempts", attempts)
			return
		}
		w.Metrics.IncFailed()
		w.fail(ctx, log, ev, outbox.Failure{
			Reason:    err.Error(),
			Attempts:  ev.Attempts + attempts,
			Permanent: !retryable(err),
		})
		return
	}

	// Record the key before acknowledging: if the ack is lost, the next
	// poll sees the key and only re-acknowledges.
	if err := w.Store.MarkProcessed(ev.IdempotencyKey, w.now()); err != nil {
		log.Error("could not persist idempotency key", "error", err.Error())
	}
	w.Metrics.IncProcessed(w.now())
	log.Info("event delivered", "attempts", attempts)
	w.ack(ctx, log, ev)
}

// deliver publishes ev, retrying retryable failures with backoff. It returns
// the number of attempts made in this call.
func (w *Worker) deliver(ctx context.Context, log *slog.Logger, ev outbox.Event) (int, error) {
	maxAttempts := max(w.MaxAttempts, 1)
	var err error
	for attempt := 1; attempt <= maxAttempts; attempt++ {
		err = w.Publisher.Publish(ctx, ev)
		if err == nil {
			return attempt, nil
		}
		if ctx.Err() != nil || !retryable(err) {
			return attempt, err
		}
		if attempt == maxAttempts {
			break
		}
		delay := w.Backoff.Delay(attempt)
		log.Warn("delivery attempt failed; retrying", "attempt", attempt, "retry_in", delay.String(), "error", err.Error())
		if sleepErr := retry.Sleep(ctx, delay); sleepErr != nil {
			return attempt, sleepErr
		}
	}
	return maxAttempts, err
}

func (w *Worker) ack(ctx context.Context, log *slog.Logger, ev outbox.Event) {
	rctx, cancel := w.reportContext(ctx)
	defer cancel()
	if err := w.Outbox.Ack(rctx, ev.EventID); err != nil {
		log.Warn("ack failed; the event will be redelivered and acknowledged again", "error", err.Error())
	}
}

func (w *Worker) fail(ctx context.Context, log *slog.Logger, ev outbox.Event, f outbox.Failure) {
	log.Error("delivery failed", "attempts", f.Attempts, "permanent", f.Permanent, "reason", f.Reason)
	rctx, cancel := w.reportContext(ctx)
	defer cancel()
	if err := w.Outbox.Fail(rctx, ev.EventID, f); err != nil {
		log.Warn("could not report failure; the event stays pending", "error", err.Error())
	}
}

func (w *Worker) reportContext(ctx context.Context) (context.Context, context.CancelFunc) {
	timeout := w.ReportTimeout
	if timeout <= 0 {
		timeout = 5 * time.Second
	}
	return context.WithTimeout(context.WithoutCancel(ctx), timeout)
}

func (w *Worker) batchSize() int {
	if w.BatchSize <= 0 {
		return 10
	}
	return w.BatchSize
}

func (w *Worker) now() time.Time {
	if w.Now != nil {
		return w.Now()
	}
	return time.Now()
}

func (w *Worker) logger() *slog.Logger {
	if w.Logger != nil {
		return w.Logger
	}
	return slog.Default()
}
