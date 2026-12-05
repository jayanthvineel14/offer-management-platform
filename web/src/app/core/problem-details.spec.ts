import { HttpErrorResponse } from '@angular/common/http';
import { FormArray, FormControl, FormGroup } from '@angular/forms';

import { applyProblemDetails, problemMessage, toFormPath } from './problem-details';

function problem(body: object, status = 400): HttpErrorResponse {
  return new HttpErrorResponse({ status, error: body });
}

describe('problem details', () => {
  it('converts API field paths to form paths', () => {
    expect(toFormPath('endDate')).toBe('endDate');
    expect(toFormPath('audience.segmentCode')).toBe('audience.segmentCode');
    expect(toFormPath('eligibility[1].values')).toBe('eligibility.1.values');
  });

  it('puts field errors on the matching controls', () => {
    const form = new FormGroup({
      endDate: new FormControl('2026-04-01'),
      eligibility: new FormArray([
        new FormGroup({ values: new FormControl('18') }),
        new FormGroup({ values: new FormControl('XX') }),
      ]),
      audience: new FormGroup({ segmentCode: new FormControl('x') }),
    });
    const unmatched = applyProblemDetails(
      form,
      problem({
        code: 'validation_failed',
        errors: [
          { field: 'endDate', message: 'must be after the start date' },
          {
            field: 'eligibility[1].values',
            message: 'XX is not a Canadian province or territory code',
          },
          { field: 'audience.segmentCode', message: 'segment codes use A-Z' },
          { field: 'X-User', message: 'header is required' },
        ],
      }),
    );

    expect(form.get('endDate')?.errors).toEqual({ server: 'must be after the start date' });
    expect(form.get('endDate')?.touched).toBe(true);
    expect(form.get('eligibility.1.values')?.hasError('server')).toBe(true);
    expect(form.get('eligibility.0.values')?.errors).toBeNull();
    expect(form.get('audience.segmentCode')?.hasError('server')).toBe(true);
    expect(unmatched).toEqual(['X-User header is required']);
  });

  it('clears a server error once the user edits the field', () => {
    const form = new FormGroup({ endDate: new FormControl('2026-04-01') });
    applyProblemDetails(form, problem({ errors: [{ field: 'endDate', message: 'bad' }] }));
    form.get('endDate')?.setValue('2026-05-01');
    expect(form.get('endDate')?.errors).toBeNull();
  });

  it('summarizes failures in one line', () => {
    expect(
      problemMessage(problem({ detail: 'If-Match names version 1', requestId: 'r-1' }, 412)),
    ).toBe('If-Match names version 1 (request r-1)');
    expect(problemMessage(new HttpErrorResponse({ status: 0 }))).toBe(
      'The offer service is not reachable.',
    );
    expect(problemMessage(new Error('boom'))).toBe('Something went wrong. Please try again.');
  });
});
