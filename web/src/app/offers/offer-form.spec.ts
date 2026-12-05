import { offer } from '../testing/fixtures';
import { addDays, emptyOfferForm, splitValues, toOfferForm, toOfferRequest } from './offer-form';

describe('offer form mapping', () => {
  it('splits comma separated rule values', () => {
    expect(splitValues(' ON, QC ,, BC ')).toEqual(['ON', 'QC', 'BC']);
    expect(splitValues('')).toEqual([]);
  });

  it('builds the API request from form values', () => {
    const request = toOfferRequest({
      ...emptyOfferForm(),
      name: '  Spring Cashback ',
      productCode: 'CC-CASHBACK',
      startDate: '2026-04-01',
      endDate: '2026-04-30',
      budgetCap: 250000,
      terms: { introRate: 1.99, introRateMonths: 6, creditLimitMin: 500, creditLimitMax: null },
      disclaimer: ' Standard APR applies after 6 months. ',
      messages: {
        EMAIL: { subject: ' Hello ', body: 'Body %%unsub_center_url%%' },
        SMS: { subject: '', body: 'Reply STOP to opt out.' },
        PUSH: { subject: 'Not selected', body: 'Dropped' },
      },
      eligibility: [{ type: 'PROVINCE', values: 'ON, QC' }],
      audience: {
        segmentCode: ' MASS_RETAIL ',
        channels: ['EMAIL', 'SMS'],
        controlGroupPercent: 10,
        priority: 70,
        valueScore: 145.5,
        audienceCap: 200000,
      },
    });
    expect(request).toEqual({
      name: 'Spring Cashback',
      productCode: 'CC-CASHBACK',
      startDate: '2026-04-01',
      endDate: '2026-04-30',
      budgetCap: 250000,
      terms: { introRate: 1.99, introRateMonths: 6, creditLimitMin: 500 },
      disclaimer: 'Standard APR applies after 6 months.',
      messages: {
        EMAIL: { subject: 'Hello', body: 'Body %%unsub_center_url%%' },
        SMS: { subject: null, body: 'Reply STOP to opt out.' },
      },
      eligibility: [{ type: 'PROVINCE', values: ['ON', 'QC'] }],
      audience: {
        segmentCode: 'MASS_RETAIL',
        channels: ['EMAIL', 'SMS'],
        controlGroupPercent: 10,
        priority: 70,
        valueScore: 145.5,
        audienceCap: 200000,
      },
    });
  });

  it('round trips an offer through the form', () => {
    const o = offer();
    const form = toOfferForm(o);
    expect(form.eligibility).toEqual([{ type: 'PROVINCE', values: 'ON, QC' }]);
    expect(form.messages).toEqual({
      EMAIL: { subject: 'Spring offer', body: 'Apply now. %%unsub_center_url%%' },
    });
    expect(toOfferRequest(form)).toEqual({
      name: o.name,
      productCode: o.productCode,
      startDate: o.startDate,
      endDate: o.endDate,
      budgetCap: o.budgetCap,
      terms: o.terms,
      disclaimer: o.disclaimer,
      messages: o.messages,
      eligibility: o.eligibility,
      audience: o.audience,
    });
  });

  it('adds days across month ends', () => {
    expect(addDays('2026-04-01', 30)).toBe('2026-05-01');
    expect(addDays('2026-12-15', 30)).toBe('2027-01-14');
  });
});
