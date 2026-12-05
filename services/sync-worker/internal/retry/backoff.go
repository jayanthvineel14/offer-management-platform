// Package retry implements exponential backoff with full jitter.
package retry

import (
	"context"
	"math/rand/v2"
	"time"
)

// Backoff computes retry delays using the "full jitter" strategy: the delay
// before retry n is a uniformly random duration between zero and
// min(Max, Base * 2^(n-1)). Spreading retries this way keeps a fleet of
// workers from hammering a recovering downstream in lockstep.
type Backoff struct {
	Base time.Duration
	Max  time.Duration
	// Rand returns a pseudo-random number in [0, n). When nil, math/rand/v2 is used.
	Rand func(n int64) int64
}

// Ceiling returns the upper bound of the delay for the given 1-based attempt.
func (b Backoff) Ceiling(attempt int) time.Duration {
	if b.Base <= 0 {
		return 0
	}
	if attempt < 1 {
		attempt = 1
	}
	ceiling := b.Base
	for i := 1; i < attempt; i++ {
		if b.Max > 0 && ceiling >= b.Max/2 {
			return b.Max
		}
		ceiling *= 2
	}
	if b.Max > 0 && ceiling > b.Max {
		return b.Max
	}
	return ceiling
}

// Delay returns a jittered delay for the given 1-based attempt.
func (b Backoff) Delay(attempt int) time.Duration {
	ceiling := b.Ceiling(attempt)
	if ceiling <= 0 {
		return 0
	}
	random := b.Rand
	if random == nil {
		random = rand.Int64N
	}
	return time.Duration(random(int64(ceiling) + 1))
}

// Sleep waits for d or until ctx is done, whichever comes first. It returns
// ctx.Err() when the context ends the wait early.
func Sleep(ctx context.Context, d time.Duration) error {
	if d <= 0 {
		return ctx.Err()
	}
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}
