package retry

import (
	"context"
	"errors"
	"testing"
	"time"
)

func TestCeilingDoublesUntilCapped(t *testing.T) {
	b := Backoff{Base: 100 * time.Millisecond, Max: time.Second}
	want := []time.Duration{
		100 * time.Millisecond,
		200 * time.Millisecond,
		400 * time.Millisecond,
		800 * time.Millisecond,
		time.Second,
		time.Second,
	}
	for i, w := range want {
		if got := b.Ceiling(i + 1); got != w {
			t.Errorf("Ceiling(%d) = %v, want %v", i+1, got, w)
		}
	}
	if got := b.Ceiling(200); got != time.Second {
		t.Errorf("Ceiling(200) = %v, want cap without overflow", got)
	}
}

func TestDelayUsesFullJitterRange(t *testing.T) {
	var gotN int64
	b := Backoff{
		Base: 100 * time.Millisecond,
		Max:  time.Second,
		Rand: func(n int64) int64 { gotN = n; return n - 1 },
	}
	d := b.Delay(3)
	if gotN != int64(400*time.Millisecond)+1 {
		t.Fatalf("random range = %d, want [0, 400ms]", gotN)
	}
	if d != 400*time.Millisecond {
		t.Fatalf("Delay = %v, want upper bound 400ms", d)
	}

	b.Rand = func(int64) int64 { return 0 }
	if d := b.Delay(3); d != 0 {
		t.Fatalf("Delay = %v, want 0 for lowest random value", d)
	}
}

func TestDelayStaysWithinBounds(t *testing.T) {
	b := Backoff{Base: 10 * time.Millisecond, Max: 50 * time.Millisecond}
	for attempt := 1; attempt <= 10; attempt++ {
		for range 50 {
			d := b.Delay(attempt)
			if d < 0 || d > b.Ceiling(attempt) {
				t.Fatalf("Delay(%d) = %v outside [0, %v]", attempt, d, b.Ceiling(attempt))
			}
		}
	}
}

func TestZeroBaseMeansNoDelay(t *testing.T) {
	if d := (Backoff{}).Delay(5); d != 0 {
		t.Fatalf("Delay = %v, want 0", d)
	}
}

func TestSleepStopsWhenContextIsCancelled(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	start := time.Now()
	err := Sleep(ctx, time.Minute)
	if !errors.Is(err, context.Canceled) {
		t.Fatalf("Sleep error = %v, want context.Canceled", err)
	}
	if time.Since(start) > time.Second {
		t.Fatal("Sleep did not return promptly after cancellation")
	}
}

func TestSleepWaitsForDuration(t *testing.T) {
	if err := Sleep(context.Background(), time.Millisecond); err != nil {
		t.Fatalf("Sleep error = %v", err)
	}
}
