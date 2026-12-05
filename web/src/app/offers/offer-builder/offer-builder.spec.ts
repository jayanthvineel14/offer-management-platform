import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router, provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';

import { CARD_DISCLAIMER, CHANNEL_LIMITS, PRODUCTS, offer } from '../../testing/fixtures';
import { OfferBuilder } from './offer-builder';

@Component({ template: '' })
class Placeholder {}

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

  async function openNew(): Promise<OfferBuilder> {
    const builder = await harness.navigateByUrl('/offers/new', OfferBuilder);
    http.expectOne('/api/v1/products').flush(PRODUCTS);
    http.expectOne('/api/v1/channels').flush(CHANNEL_LIMITS);
    return builder;
  }

  it('creates a draft with product terms and a message per channel', async () => {
    const builder = await openNew();

    builder.form.patchValue({
      name: 'Spring Cashback',
      productCode: 'CC-CASHBACK',
      startDate: '2026-04-01',
      endDate: '2026-04-30',
      budgetCap: 250000,
      disclaimer: CARD_DISCLAIMER,
    });
    expect(Object.keys(builder.terms.controls)).toEqual([
      'introRate',
      'introRateMonths',
      'creditLimitMin',
      'creditLimitMax',
    ]);
    builder.terms.patchValue({ introRate: 1.99, introRateMonths: 6, creditLimitMin: 500 });
    builder.terms.controls['creditLimitMax'].setValue(15000);
    builder.toggleChannel('SMS', true);
    expect(Object.keys(builder.messages.controls)).toEqual(['EMAIL', 'SMS']);
    builder.messages.controls['EMAIL'].setValue({
      subject: '1.99% on purchases',
      body: 'Apply today. %%unsub_center_url%%',
    });
    builder.messages.controls['SMS'].setValue({ subject: '', body: 'Reply STOP to opt out.' });
    builder.form.controls.audience.patchValue({ segmentCode: 'MASS_RETAIL', priority: 70 });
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
      startDate: '2026-04-01',
      endDate: '2026-04-30',
      budgetCap: 250000,
      terms: { introRate: 1.99, introRateMonths: 6, creditLimitMin: 500, creditLimitMax: 15000 },
      disclaimer: CARD_DISCLAIMER,
      messages: {
        EMAIL: { subject: '1.99% on purchases', body: 'Apply today. %%unsub_center_url%%' },
        SMS: { subject: null, body: 'Reply STOP to opt out.' },
      },
      eligibility: [{ type: 'PROVINCE', values: ['ON', 'QC'] }],
      audience: {
        segmentCode: 'MASS_RETAIL',
        channels: ['EMAIL', 'SMS'],
        controlGroupPercent: 10,
        priority: 70,
        valueScore: 0,
        audienceCap: 100000,
      },
    });
    create.flush(offer({ id: 'offer-9', status: 'DRAFT', version: 1 }));
    await harness.fixture.whenStable();
    expect(TestBed.inject(Router).url).toBe('/offers/offer-9');
  });

  it('rebuilds the terms from the schema when the product changes', async () => {
    const builder = await openNew();
    builder.form.controls.productCode.setValue('CC-CASHBACK');
    const terms = builder.terms;
    terms.controls['introRate'].setValue(1.999);
    expect(terms.controls['introRate'].hasError('scale')).toBe(true);
    terms.controls['creditLimitMin'].setValue(9000);
    terms.controls['creditLimitMax'].setValue(5000);
    terms.markAsDirty();
    expect(builder.termError('creditLimitMax')).toBe('Must be at least the minimum credit limit');
    expect(builder.termError('introRateMonths')).toBe(
      'Required when introductory purchase rate is set',
    );

    builder.form.controls.productCode.setValue('GIC-TERM');
    expect(Object.keys(terms.controls)).toEqual(['bonusRate', 'termMonths']);
    terms.controls['termMonths'].setValue(13);
    terms.controls['termMonths'].markAsTouched();
    expect(builder.termError('termMonths')).toBe('Choose one of 6, 12, 18');

    builder.form.controls.disclaimer.setValue('Bonus rate for new deposits only.');
    builder.form.controls.disclaimer.markAsTouched();
    expect(builder.errorFor('disclaimer')).toBe('Must mention "CDIC"');
  });

  it('applies each channel limit to its message', async () => {
    const builder = await openNew();
    builder.toggleChannel('SMS', true);
    builder.toggleChannel('PUSH', true);
    const sms = builder.messages.controls['SMS'];
    sms.controls.body.setValue('x'.repeat(161));
    sms.controls.body.markAsTouched();
    expect(builder.errorFor('messages.SMS.body')).toBe('At most 160 characters');
    sms.controls.body.setValue('Short text without the keyword');
    expect(builder.errorFor('messages.SMS.body')).toBe('Must include STOP');
    const push = builder.messages.controls['PUSH'];
    push.controls.subject.setValue('t'.repeat(41));
    push.controls.subject.markAsTouched();
    expect(builder.errorFor('messages.PUSH.subject')).toBe('At most 40 characters');
    expect(builder.lengthOf('PUSH', 'subject')).toBe(41);

    builder.toggleChannel('SMS', false);
    expect(Object.keys(builder.messages.controls)).toEqual(['EMAIL', 'PUSH']);
    builder.toggleChannel('SMS', true);
    expect(builder.messages.controls['SMS'].controls.body.value).toBe(
      'Short text without the keyword',
    );
  });

  it('loads an offer for editing, sends If-Match and shows server field errors', async () => {
    const builder = await harness.navigateByUrl('/offers/offer-1/edit', OfferBuilder);
    http.expectOne('/api/v1/products').flush(PRODUCTS);
    http.expectOne('/api/v1/channels').flush(CHANNEL_LIMITS);
    http.expectOne('/api/v1/offers/offer-1').flush(offer({ version: 3 }));

    expect(builder.form.controls.name.value).toBe('Spring Cashback');
    expect(builder.terms.controls['creditLimitMax'].value).toBe(15000);
    expect(builder.messages.controls['EMAIL'].controls.subject.value).toBe('Spring offer');
    expect(builder.rules.at(0).controls.values.value).toBe('ON, QC');

    builder.terms.controls['introRate'].setValue(2.49);
    await afterDebounce();
    const overlap = http.expectOne((req) => req.url === '/api/v1/offers/overlaps');
    expect(overlap.request.params.get('excludeOfferId')).toBe('offer-1');
    overlap.flush({ overlapping: false, conflicts: [] });

    builder.save();
    const update = http.expectOne({ method: 'PUT', url: '/api/v1/offers/offer-1' });
    expect(update.request.headers.get('If-Match')).toBe('"3"');
    expect(update.request.body.terms.introRate).toBe(2.49);
    update.flush(
      {
        title: 'Validation failed',
        detail: 'The request has 2 invalid field(s)',
        code: 'validation_failed',
        errors: [
          { field: 'terms.introRate', message: 'must be between 0 and 1.99' },
          { field: 'messages.PUSH', message: 'is not a channel of this offer' },
        ],
      },
      { status: 400, statusText: 'Bad Request' },
    );

    expect(builder.termError('introRate')).toBe('must be between 0 and 1.99');
    expect(builder.formError()).toBe('messages.PUSH is not a channel of this offer');
  });

  it('resets rule values when the rule type changes', async () => {
    const builder = await openNew();
    builder.addRule('MIN_AGE');
    const rule = builder.rules.at(0);
    expect(rule.controls.values.value).toBe('18');
    rule.controls.type.setValue('PROVINCE');
    expect(rule.controls.values.value).toBe('ON');
    rule.controls.type.setValue('CREDIT_SCORE_BAND');
    expect(rule.controls.values.value).toBe('GOOD, VERY_GOOD, EXCELLENT');

    builder.removeRule(0);
    expect(builder.rules.length).toBe(0);
  });

  it('suggests an end date 30 days after the start date', async () => {
    const builder = await openNew();
    builder.form.controls.startDate.setValue('2026-04-01');
    expect(builder.form.controls.endDate.value).toBe('2026-05-01');
  });
});
