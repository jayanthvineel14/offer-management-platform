import { AbstractControl, AsyncValidatorFn, ValidationErrors, ValidatorFn } from '@angular/forms';
import {
  Observable,
  SchedulerLike,
  asyncScheduler,
  catchError,
  map,
  of,
  switchMap,
  take,
  tap,
  timer,
} from 'rxjs';

import { OverlapQuery, OverlapResult } from '../core/models';

/** Group validator: the end date must be after the start date. Dates are ISO strings, so they compare as text. */
export const dateRangeValidator: ValidatorFn = (
  group: AbstractControl,
): ValidationErrors | null => {
  const start = group.get('startDate')?.value as string | null | undefined;
  const end = group.get('endDate')?.value as string | null | undefined;
  if (!start || !end) {
    return null;
  }
  return end > start ? null : { dateRange: { start, end } };
};

/** Group validator: the discount may not exceed the selected product's cap. */
export function discountWithinCapValidator(
  capFor: (productCode: string) => number | undefined,
): ValidatorFn {
  return (group: AbstractControl): ValidationErrors | null => {
    const productCode = group.get('productCode')?.value as string | null | undefined;
    const raw = group.get('discountPercent')?.value as number | string | null | undefined;
    if (!productCode || raw === null || raw === undefined || raw === '') {
      return null;
    }
    const cap = capFor(productCode);
    const discount = Number(raw);
    if (cap === undefined || Number.isNaN(discount)) {
      return null;
    }
    return discount > cap ? { discountOverCap: { cap, actual: discount } } : null;
  };
}

export interface OverlapValidatorOptions {
  /** Quiet period before the request is sent. */
  debounceMs?: number;
  /** The offer being edited, which must not conflict with itself. */
  excludeOfferId?: () => string | null;
  scheduler?: SchedulerLike;
}

/**
 * Async group validator that asks the API whether another offer for the same
 * product overlaps the chosen dates.
 *
 * Each value change makes Angular unsubscribe from the previous validation.
 * Because the request is started with switchMap from the debounce timer, that
 * unsubscribe either cancels the timer before any request is made or cancels
 * the in-flight request, so a slow response for old dates can never overwrite
 * the result for the current ones. The last answer is cached so editing an
 * unrelated field does not repeat the request. If the check itself fails the
 * form is not blocked; the server repeats the check on save.
 */
export function overlapValidator(
  check: (query: OverlapQuery) => Observable<OverlapResult>,
  options: OverlapValidatorOptions = {},
): AsyncValidatorFn {
  const debounceMs = options.debounceMs ?? 400;
  const scheduler = options.scheduler ?? asyncScheduler;
  let last: { key: string; errors: ValidationErrors | null } | null = null;

  return (group: AbstractControl): Observable<ValidationErrors | null> => {
    const query = overlapQuery(group, options.excludeOfferId?.() ?? null);
    if (!query) {
      return of(null);
    }
    const key = JSON.stringify(query);
    if (last?.key === key) {
      return of(last.errors);
    }
    return timer(debounceMs, scheduler).pipe(
      switchMap(() => check(query)),
      // Angular combines async validators with forkJoin, so the result must complete.
      take(1),
      map((result): ValidationErrors | null =>
        result.overlapping ? { overlap: result.conflicts } : null,
      ),
      tap((errors) => (last = { key, errors })),
      catchError(() => of(null)),
    );
  };
}

function overlapQuery(group: AbstractControl, excludeOfferId: string | null): OverlapQuery | null {
  const productCode = group.get('productCode')?.value as string | null | undefined;
  const startDate = group.get('startDate')?.value as string | null | undefined;
  const endDate = group.get('endDate')?.value as string | null | undefined;
  if (!productCode || !startDate || !endDate || endDate < startDate) {
    return null;
  }
  return { productCode, startDate, endDate, excludeOfferId };
}
