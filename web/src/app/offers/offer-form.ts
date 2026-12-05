import { Channel, Offer, OfferRequest, RuleType } from '../core/models';

/** Rule values are typed as one comma-separated string in the form. */
export interface RuleFormValue {
  type: RuleType;
  values: string;
}

export interface OfferFormValue {
  name: string;
  productCode: string;
  discountPercent: number | null;
  startDate: string;
  endDate: string;
  budgetCap: number | null;
  eligibility: RuleFormValue[];
  audience: {
    segmentCode: string;
    channels: Channel[];
    controlGroupPercent: number;
  };
}

export const RULE_TYPES: readonly { value: RuleType; label: string; hint: string }[] = [
  { value: 'MIN_AGE', label: 'Minimum age', hint: 'e.g. 18' },
  { value: 'PROVINCE', label: 'Province', hint: 'e.g. ON, QC' },
  { value: 'SEGMENT', label: 'Segment', hint: 'e.g. MASS_RETAIL' },
  { value: 'MIN_TENURE_MONTHS', label: 'Minimum tenure (months)', hint: 'e.g. 6' },
];

export const CHANNELS: readonly Channel[] = ['EMAIL', 'SMS', 'PUSH', 'IN_APP'];

export function defaultRuleValues(type: RuleType): string {
  switch (type) {
    case 'MIN_AGE':
      return '18';
    case 'MIN_TENURE_MONTHS':
      return '6';
    case 'PROVINCE':
      return 'ON';
    case 'SEGMENT':
      return '';
  }
}

export function emptyOfferForm(): OfferFormValue {
  return {
    name: '',
    productCode: '',
    discountPercent: null,
    startDate: '',
    endDate: '',
    budgetCap: null,
    eligibility: [],
    audience: { segmentCode: '', channels: ['EMAIL'], controlGroupPercent: 10 },
  };
}

export function splitValues(values: string): string[] {
  return values
    .split(',')
    .map((v) => v.trim())
    .filter((v) => v.length > 0);
}

export function toOfferRequest(value: OfferFormValue): OfferRequest {
  return {
    name: value.name.trim(),
    productCode: value.productCode,
    discountPercent: Number(value.discountPercent),
    startDate: value.startDate,
    endDate: value.endDate,
    budgetCap: Number(value.budgetCap),
    eligibility: value.eligibility.map((rule) => ({
      type: rule.type,
      values: splitValues(rule.values),
    })),
    audience: {
      segmentCode: value.audience.segmentCode.trim(),
      channels: [...value.audience.channels],
      controlGroupPercent: Number(value.audience.controlGroupPercent),
    },
  };
}

export function toOfferForm(offer: Offer): OfferFormValue {
  return {
    name: offer.name,
    productCode: offer.productCode,
    discountPercent: offer.discountPercent,
    startDate: offer.startDate,
    endDate: offer.endDate,
    budgetCap: offer.budgetCap,
    eligibility: offer.eligibility.map((rule) => ({
      type: rule.type,
      values: rule.values.join(', '),
    })),
    audience: {
      segmentCode: offer.audience.segmentCode,
      channels: [...offer.audience.channels],
      controlGroupPercent: offer.audience.controlGroupPercent,
    },
  };
}

/** Adds days to an ISO date (yyyy-mm-dd) in UTC, so time zones never shift the result. */
export function addDays(isoDate: string, days: number): string {
  const date = new Date(`${isoDate}T00:00:00Z`);
  date.setUTCDate(date.getUTCDate() + days);
  return date.toISOString().slice(0, 10);
}
