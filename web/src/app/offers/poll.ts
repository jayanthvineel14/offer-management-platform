import { Observable, SchedulerLike, asyncScheduler, exhaustMap, takeWhile, timer } from 'rxjs';

/**
 * Calls fetch immediately and then every intervalMs until done() is true,
 * emitting every result including the final one. A slow response is never
 * overlapped by the next call: ticks are skipped while a request is in flight.
 */
export function pollUntil<T>(
  fetch: () => Observable<T>,
  done: (value: T) => boolean,
  intervalMs = 2000,
  scheduler: SchedulerLike = asyncScheduler,
): Observable<T> {
  return timer(0, intervalMs, scheduler).pipe(
    exhaustMap(() => fetch()),
    takeWhile((value) => !done(value), true),
  );
}
