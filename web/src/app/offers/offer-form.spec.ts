import { Offer } from '../core/models';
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
      discountPercent: 15,
      startDate: '2026-04-01',
      endDate: '2026-04-30',
      budgetCap: 250000,
      eligibility: [{ type: 'PROVINCE', values: 'ON, QC' }],
      audience: {
        segmentCode: ' MASS_RETAIL ',
        channels: ['EMAIL', 'SMS'],
        controlGroupPercent: 10,
      },
    });
    expect(request).toEqual({
      name: 'Spring Cashback',
      productCode: 'CC-CASHBACK',
      discountPercent: 15,
      startDate: '2026-04-01',
      endDate: '2026-04-30',
      budgetCap: 250000,
      eligibility: [{ type: 'PROVINCE', values: ['ON', 'QC'] }],
      audience: { segmentCode: 'MASS_RETAIL', channels: ['EMAIL', 'SMS'], controlGroupPercent: 10 },
    });
  });

  it('round trips an offer through the form', () => {
    const offer = {
      name: 'Spring Cashback',
      productCode: 'CC-CASHBACK',
      discountPercent: 15,
      startDate: '2026-04-01',
      endDate: '2026-04-30',
      budgetCap: 250000,
      eligibility: [{ type: 'MIN_AGE', values: ['18'] }],
      audience: { segmentCode: 'MASS_RETAIL', channels: ['EMAIL'], controlGroupPercent: 5 },
    } as Offer;
    const form = toOfferForm(offer);
    expect(form.eligibility).toEqual([{ type: 'MIN_AGE', values: '18' }]);
    expect(toOfferRequest(form)).toEqual({
      name: offer.name,
      productCode: offer.productCode,
      discountPercent: offer.discountPercent,
      startDate: offer.startDate,
      endDate: offer.endDate,
      budgetCap: offer.budgetCap,
      eligibility: offer.eligibility,
      audience: offer.audience,
    });
  });

  it('adds days across month ends', () => {
    expect(addDays('2026-04-01', 30)).toBe('2026-05-01');
    expect(addDays('2026-12-15', 30)).toBe('2027-01-14');
  });
});
