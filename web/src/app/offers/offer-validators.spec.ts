import { FormControl, FormGroup } from '@angular/forms';
import { Observable, Subject, VirtualTimeScheduler, of, throwError } from 'rxjs';

import { OfferSummary, OverlapQuery, OverlapResult, TermField } from '../core/models';
import {
  containsText,
  dateRangeValidator,
  maxDecimals,
  mentionsAll,
  oneOf,
  overlapValidator,
  termConstraintsValidator,
  termValidators,
} from './offer-validators';

const conflict: OfferSummary = {
  id: 'offer-1',
  name: 'Spring Cashback',
  productCode: 'CC-CASHBACK',
  startDate: '2026-04-01',
  endDate: '2026-04-30',
  status: 'LIVE',
  version: 1,
  updatedAt: '2026-03-01T10:00:00Z',
};
const noOverlap: OverlapResult = { overlapping: false, conflicts: [] };
const overlap: OverlapResult = { overlapping: true, conflicts: [conflict] };

function datesGroup(start = '', end = ''): FormGroup {
  return new FormGroup(
    { startDate: new FormControl(start), endDate: new FormControl(end) },
    dateRangeValidator,
  );
}

describe('dateRangeValidator', () => {
  it('accepts an end date after the start date', () => {
    expect(datesGroup('2026-04-01', '2026-04-30').errors).toBeNull();
  });

  it('rejects an end date on or before the start date', () => {
    expect(datesGroup('2026-04-30', '2026-04-01').errors).toEqual({
      dateRange: { start: '2026-04-30', end: '2026-04-01' },
    });
    expect(datesGroup('2026-04-01', '2026-04-01').hasError('dateRange')).toBe(true);
  });

  it('waits until both dates are present', () => {
    expect(datesGroup('2026-04-01', '').errors).toBeNull();
  });
});

describe('term validators', () => {
  const rate: TermField = {
    name: 'introRate',
    label: 'Introductory rate',
    type: 'DECIMAL',
    required: true,
    min: 0,
    max: 19.99,
    scale: 2,
    unit: '%',
    options: [],
  };
  const term: TermField = {
    name: 'termMonths',
    label: 'Term',
    type: 'INTEGER',
    required: false,
    min: null,
    max: null,
    scale: 0,
    unit: 'months',
    options: ['6', '12'],
  };
  const control = (field: TermField, value: unknown) =>
    new FormControl(value, termValidators(field));

  it('checks bounds, decimals and required values from the schema', () => {
    expect(control(rate, 19.99).errors).toBeNull();
    expect(control(rate, 20).hasError('max')).toBe(true);
    expect(control(rate, -1).hasError('min')).toBe(true);
    expect(control(rate, 1.999).errors).toEqual({ scale: { max: 2, actual: 3 } });
    expect(control(rate, null).hasError('required')).toBe(true);
  });

  it('limits a field to its allowed values', () => {
    expect(control(term, 12).errors).toBeNull();
    expect(control(term, 13).errors).toEqual({ oneOf: { options: ['6', '12'] } });
    expect(control(term, null).errors).toBeNull();
  });

  it('counts decimals without trailing zeros and treats empty as unset', () => {
    expect(new FormControl('1.50', maxDecimals(1)).errors).toBeNull();
    expect(new FormControl('', maxDecimals(0)).errors).toBeNull();
    expect(new FormControl('a', oneOf(['b'])).hasError('oneOf')).toBe(true);
  });

  it('reports rules between terms on the field they belong to', () => {
    const group = new FormGroup(
      {
        creditLimitMin: new FormControl<number | null>(9000),
        creditLimitMax: new FormControl<number | null>(5000),
        introRate: new FormControl<number | null>(0),
        introRateMonths: new FormControl<number | null>(null),
      },
      termConstraintsValidator([
        { kind: 'AT_MOST', field: 'creditLimitMin', other: 'creditLimitMax' },
        { kind: 'REQUIRES', field: 'introRate', other: 'introRateMonths' },
      ]),
    );
    expect(group.errors).toEqual({
      terms: [
        { field: 'creditLimitMax', kind: 'atLeast', other: 'creditLimitMin' },
        { field: 'introRateMonths', kind: 'requiredWith', other: 'introRate' },
      ],
    });
    group.patchValue({ creditLimitMax: 9000, introRateMonths: 6 });
    expect(group.errors).toBeNull();
  });
});

describe('content validators', () => {
  it('requires every disclaimer phrase, ignoring case', () => {
    expect(new FormControl('Standard apr applies', mentionsAll(['APR'])).errors).toBeNull();
    expect(new FormControl('No rate here', mentionsAll(['APR', 'CDIC'])).errors).toEqual({
      missingPhrases: ['APR', 'CDIC'],
    });
    expect(new FormControl('', mentionsAll(['APR'])).errors).toBeNull();
  });

  it('requires opt-out text exactly as written', () => {
    expect(new FormControl('Reply STOP to opt out', containsText('STOP')).errors).toBeNull();
    expect(new FormControl('Reply stop to opt out', containsText('STOP')).errors).toEqual({
      missingText: 'STOP',
    });
  });
});

describe('overlapValidator', () => {
  let scheduler: VirtualTimeScheduler;

  function scheduleGroup(
    check: (q: OverlapQuery) => Observable<OverlapResult>,
    excludeOfferId?: () => string | null,
  ) {
    return new FormGroup(
      {
        productCode: new FormControl(''),
        startDate: new FormControl(''),
        endDate: new FormControl(''),
      },
      {
        asyncValidators: [overlapValidator(check, { debounceMs: 400, scheduler, excludeOfferId })],
      },
    );
  }

  const april = { productCode: 'CC-CASHBACK', startDate: '2026-04-01', endDate: '2026-04-30' };

  beforeEach(() => {
    scheduler = new VirtualTimeScheduler();
  });

  it('debounces and only asks about the latest dates', () => {
    const check = vi.fn((_: OverlapQuery) => of(noOverlap));
    const group = scheduleGroup(check);

    group.setValue(april);
    group.patchValue({ endDate: '2026-05-31' });
    expect(group.pending).toBe(true);
    expect(check).not.toHaveBeenCalled();

    scheduler.flush();
    expect(check).toHaveBeenCalledTimes(1);
    expect(check).toHaveBeenCalledWith({ ...april, endDate: '2026-05-31', excludeOfferId: null });
    expect(group.valid).toBe(true);
  });

  it('reports conflicts as an overlap error', () => {
    const group = scheduleGroup(() => of(overlap));
    group.setValue(april);
    scheduler.flush();
    expect(group.errors).toEqual({ overlap: [conflict] });
  });

  it('drops a slow answer for dates that have since changed', () => {
    const pending = new Map<string, Subject<OverlapResult>>();
    const check = vi.fn((q: OverlapQuery) => {
      const response = new Subject<OverlapResult>();
      pending.set(q.endDate, response);
      return response;
    });
    const group = scheduleGroup(check);

    group.setValue(april);
    scheduler.flush();
    group.patchValue({ endDate: '2026-05-31' });
    scheduler.flush();
    expect(check).toHaveBeenCalledTimes(2);

    const stale = pending.get('2026-04-30')!;
    expect(stale.observed).toBe(false);
    stale.next(overlap);
    expect(group.pending).toBe(true);
    expect(group.errors).toBeNull();

    pending.get('2026-05-31')!.next(noOverlap);
    expect(group.valid).toBe(true);
  });

  it('reuses the last answer when the dates did not change', () => {
    const check = vi.fn((_: OverlapQuery) => of(overlap));
    const group = scheduleGroup(check);
    group.setValue(april);
    scheduler.flush();

    group.updateValueAndValidity();
    expect(group.pending).toBe(false);
    expect(group.hasError('overlap')).toBe(true);
    expect(check).toHaveBeenCalledTimes(1);
  });

  it('skips the request until product and dates are complete', () => {
    const check = vi.fn((_: OverlapQuery) => of(overlap));
    const group = scheduleGroup(check);
    group.setValue({ ...april, endDate: '' });
    scheduler.flush();
    expect(check).not.toHaveBeenCalled();
    expect(group.valid).toBe(true);
  });

  it('excludes the offer being edited', () => {
    const check = vi.fn((_: OverlapQuery) => of(noOverlap));
    const group = scheduleGroup(check, () => 'offer-7');
    group.setValue(april);
    scheduler.flush();
    expect(check.mock.calls[0][0].excludeOfferId).toBe('offer-7');
  });

  it('does not block the form when the check fails', () => {
    const group = scheduleGroup(() => throwError(() => new Error('network down')));
    group.setValue(april);
    scheduler.flush();
    expect(group.valid).toBe(true);
  });
});
