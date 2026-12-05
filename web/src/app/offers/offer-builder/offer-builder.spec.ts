import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { Offer, Product } from '../../core/models';
import { OfferBuilder } from './offer-builder';

@Component({ template: '' })
class Placeholder {}

const products: Product[] = [
  { code: 'CC-CASHBACK', name: 'Cashback Card', maxDiscountPercent: 50 },
];

const existing: Offer = {
  id: 'offer-1',
  status: 'APPROVED',
  version: 3,
  liveVersion: null,
  name: 'Spring Cashback',
  productCode: 'CC-CASHBACK',
  discountPercent: 15,
  startDate: '2026-04-01',
  endDate: '2026-04-30',
  budgetCap: 250000,
  eligibility: [{ type: 'PROVINCE', values: ['ON', 'QC'] }],
  audience: { segmentCode: 'MASS_RETAIL', channels: ['EMAIL'], controlGroupPercent: 10 },
  contentHash: 'abc',
  lastEditedBy: 'alice.analyst',
  createdBy: 'alice.analyst',
  approval: null,
  allowedActions: ['EDIT', 'PUBLISH'],
  createdAt: '2026-03-01T10:00:00Z',
  updatedAt: '2026-03-01T10:00:00Z',
};

/** Lets the real 400ms overlap debounce elapse. */
const afterDebounce = () => new Promise((resolve) => setTimeout(resolve, 450));

describe('OfferBuilder', () => {
  let http: HttpTestingController;
  let harness: RouterTestingHarness;

  beforeEach(async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([
          { path: 'offers/new', component: OfferBuilder },
          { path: 'offers/:id/edit', component: OfferBuilder },
          { path: 'offers/:id', component: Placeholder },
          { path: 'offers', component: Placeholder },
        ]),
        provideHttpClient(),
        provideHttpClientTesting(),
      ],
    });
    http = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
  });

  afterEach(() => http.verify());

  it('creates a draft from the form', async () => {
    const builder = await harness.navigateByUrl('/offers/new', OfferBuilder);
    http.expectOne('/api/v1/products').flush(products);

    builder.form.patchValue({
      name: 'Spring Cashback',
      productCode: 'CC-CASHBACK',
      discountPercent: 15,
      startDate: '2026-04-01',
      endDate: '2026-04-30',
      budgetCap: 250000,
      audience: { segmentCode: 'MASS_RETAIL', channels: ['EMAIL', 'SMS'], controlGroupPercent: 10 },
    });
    builder.addRule('PROVINCE');
    builder.rules.at(0).controls.values.setValue('ON, QC');

    await afterDebounce();
    const overlap = http.expectOne((req) => req.url === '/api/v1/offers/overlaps');
    expect(overlap.request.params.get('productCode')).toBe('CC-CASHBACK');
    overlap.flush({ overlapping: false, conflicts: [] });
    expect(builder.form.valid).toBe(true);

    builder.save();
    const create = http.expectOne({ method: 'POST', url: '/api/v1/offers' });
    expect(create.request.body).toEqual({
      name: 'Spring Cashback',
      productCode: 'CC-CASHBACK',
      discountPercent: 15,
      startDate: '2026-04-01',
      endDate: '2026-04-30',
      budgetCap: 250000,
      eligibility: [{ type: 'PROVINCE', values: ['ON', 'QC'] }],
      audience: { segmentCode: 'MASS_RETAIL', channels: ['EMAIL', 'SMS'], controlGroupPercent: 10 },
    });
    create.flush({ ...existing, id: 'offer-9', status: 'DRAFT', version: 1 });
    await harness.fixture.whenStable();
    expect(TestBed.inject(Router).url).toBe('/offers/offer-9');
  });

  it('loads an offer for editing, sends If-Match and shows server field errors', async () => {
    const builder = await harness.navigateByUrl('/offers/offer-1/edit', OfferBuilder);
    http.expectOne('/api/v1/products').flush(products);
    http.expectOne('/api/v1/offers/offer-1').flush(existing);

    expect(builder.form.controls.name.value).toBe('Spring Cashback');
    expect(builder.rules.length).toBe(1);
    expect(builder.rules.at(0).controls.values.value).toBe('ON, QC');

    builder.form.controls.discountPercent.setValue(20);
    await afterDebounce();
    const overlap = http.expectOne((req) => req.url === '/api/v1/offers/overlaps');
    expect(overlap.request.params.get('excludeOfferId')).toBe('offer-1');
    overlap.flush({ overlapping: false, conflicts: [] });

    builder.save();
    const update = http.expectOne({ method: 'PUT', url: '/api/v1/offers/offer-1' });
    expect(update.request.headers.get('If-Match')).toBe('"3"');
    update.flush(
      {
        title: 'Validation failed',
        detail: 'The offer has 1 invalid field(s)',
        code: 'validation_failed',
        errors: [
          {
            field: 'eligibility[0].values',
            message: 'XX is not a Canadian province or territory code',
          },
        ],
      },
      { status: 400, statusText: 'Bad Request' },
    );

    expect(builder.rules.at(0).controls.values.hasError('server')).toBe(true);
    expect(builder.errorFor('eligibility.0.values')).toBe(
      'XX is not a Canadian province or territory code',
    );
    expect(builder.formError()).toBe('The offer has 1 invalid field(s)');
  });

  it('flags a discount above the product cap', async () => {
    const builder = await harness.navigateByUrl('/offers/new', OfferBuilder);
    http.expectOne('/api/v1/products').flush(products);
    builder.form.patchValue({ productCode: 'CC-CASHBACK', discountPercent: 60 });
    expect(builder.form.hasError('discountOverCap')).toBe(true);
  });

  it('resets rule values when the rule type changes', async () => {
    const builder = await harness.navigateByUrl('/offers/new', OfferBuilder);
    http.expectOne('/api/v1/products').flush(products);

    builder.addRule('MIN_AGE');
    const rule = builder.rules.at(0);
    expect(rule.controls.values.value).toBe('18');
    rule.controls.type.setValue('PROVINCE');
    expect(rule.controls.values.value).toBe('ON');

    builder.removeRule(0);
    expect(builder.rules.length).toBe(0);
  });

  it('suggests an end date 30 days after the start date', async () => {
    const builder = await harness.navigateByUrl('/offers/new', OfferBuilder);
    http.expectOne('/api/v1/products').flush(products);
    builder.form.controls.startDate.setValue('2026-04-01');
    expect(builder.form.controls.endDate.value).toBe('2026-05-01');
  });
});
