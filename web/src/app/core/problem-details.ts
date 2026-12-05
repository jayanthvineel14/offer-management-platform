import { HttpErrorResponse } from '@angular/common/http';
import { AbstractControl } from '@angular/forms';

import { ProblemDetails } from './models';

/** Converts an API field path such as `eligibility[1].values` into a form path (`eligibility.1.values`). */
export function toFormPath(field: string): string {
  return field.replace(/\[(\d+)\]/g, '.$1');
}

export function problemOf(error: unknown): ProblemDetails | null {
  if (error instanceof HttpErrorResponse && error.error && typeof error.error === 'object') {
    return error.error as ProblemDetails;
  }
  return null;
}

/**
 * Puts server-side field errors onto the matching form controls as a
 * `server` error so they show next to the field. Returns the messages that
 * had no matching control, for display in a banner.
 */
export function applyProblemDetails(form: AbstractControl, error: unknown): string[] {
  const problem = problemOf(error);
  const unmatched: string[] = [];
  for (const { field, message } of problem?.errors ?? []) {
    const control = form.get(toFormPath(field));
    if (control) {
      control.setErrors({ ...(control.errors ?? {}), server: message });
      control.markAsTouched();
    } else {
      unmatched.push(`${field} ${message}`);
    }
  }
  return unmatched;
}

/** A one-line message for a failed request. */
export function problemMessage(error: unknown): string {
  const problem = problemOf(error);
  if (problem?.detail) {
    return problem.requestId ? `${problem.detail} (request ${problem.requestId})` : problem.detail;
  }
  if (error instanceof HttpErrorResponse && error.status === 0) {
    return 'The offer service is not reachable.';
  }
  return 'Something went wrong. Please try again.';
}
