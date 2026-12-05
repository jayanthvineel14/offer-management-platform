import {
  AbstractControl,
  AsyncValidatorFn,
  ValidationErrors,
  ValidatorFn,
  Validators,
} from '@angular/forms';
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

import { OverlapQuery, OverlapResult, TermConstraint, TermField } from '../core/models';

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

/** Validators for one term of a product's schema, mirroring the server's checks. */
export function termValidators(field: TermField): ValidatorFn[] {
  const validators: ValidatorFn[] = [];
  if (field.required) {
    validators.push(field.type === 'BOOLEAN' ? notNull : Validators.required);
  }
  if (field.type === 'DECIMAL' || field.type === 'INTEGER') {
    if (field.min !== null) {
      validators.push(Validators.min(field.min));
    }
    if (field.max !== null) {
      validators.push(Validators.max(field.max));
    }
    validators.push(maxDecimals(field.type === 'INTEGER' ? 0 : field.scale));
  }
  if (field.options.length > 0) {
    validators.push(oneOf(field.options));
  }
  return validators;
}

const notNull: ValidatorFn = (control) =>
  control.value === null || control.value === undefined ? { required: true } : null;

/** The value may have at most this many digits after the decimal point. */
export function maxDecimals(scale: number): ValidatorFn {
  return (control: AbstractControl): ValidationErrors | null => {
    const value = control.value as unknown;
    if (value === null || value === undefined || value === '') {
      return null;
    }
    const text = String(value);
    const decimals = text.includes('.') ? text.split('.')[1].replace(/0+$/, '').length : 0;
    return decimals > scale ? { scale: { max: scale, actual: decimals } } : null;
  };
}

/** The value must be one of the listed options, compared as text. */
export function oneOf(options: readonly string[]): ValidatorFn {
  return (control: AbstractControl): ValidationErrors | null => {
    const value = control.value as unknown;
    if (value === null || value === undefined || value === '') {
      return null;
    }
    return options.includes(String(value)) ? null : { oneOf: { options } };
  };
}

/**
 * Group validator for the terms of one product: AT_MOST keeps a minimum
 * below its maximum, REQUIRES makes a term mandatory once another is set.
 * Errors name the field they belong to so the form can show them there.
 */
export function termConstraintsValidator(constraints: readonly TermConstraint[]): ValidatorFn {
  return (group: AbstractControl): ValidationErrors | null => {
    const value = (group.value ?? {}) as Record<string, unknown>;
    const isSet = (name: string) =>
      value[name] !== null && value[name] !== undefined && value[name] !== '';
    const problems: TermProblem[] = [];
    for (const rule of constraints) {
      if (rule.kind === 'AT_MOST' && isSet(rule.field) && isSet(rule.other)) {
        if (Number(value[rule.field]) > Number(value[rule.other])) {
          problems.push({ field: rule.other, kind: 'atLeast', other: rule.field });
        }
      }
      if (rule.kind === 'REQUIRES' && isSet(rule.field) && !isSet(rule.other)) {
        problems.push({ field: rule.other, kind: 'requiredWith', other: rule.field });
      }
    }
    return problems.length > 0 ? { terms: problems } : null;
  };
}

export interface TermProblem {
  field: string;
  kind: 'atLeast' | 'requiredWith';
  other: string;
}

/** The text must mention every phrase, ignoring case. */
export function mentionsAll(phrases: readonly string[]): ValidatorFn {
  return (control: AbstractControl): ValidationErrors | null => {
    const text = String(control.value ?? '').toLowerCase();
    if (!text.trim()) {
      return null;
    }
    const missing = phrases.filter((p) => !text.includes(p.toLowerCase()));
    return missing.length > 0 ? { missingPhrases: missing } : null;
  };
}

/** The text must contain the given string, as written. */
export function containsText(required: string): ValidatorFn {
  return (control: AbstractControl): ValidationErrors | null => {
    const text = String(control.value ?? '');
    return !text.trim() || text.includes(required) ? null : { missingText: required };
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
