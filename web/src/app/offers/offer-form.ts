import { Channel, Message, Offer, OfferRequest, RuleType, TermValue } from '../core/models';

/** Rule values are typed as one comma-separated string in the form. */
export interface RuleFormValue {
  type: RuleType;
  values: string;
}

export interface MessageFormValue {
  subject: string;
  body: string;
}

export interface OfferFormValue {
  name: string;
  productCode: string;
  startDate: string;
  endDate: string;
  budgetCap: number | null;
  /** Keyed by the product's term names; null means not set. */
  terms: Record<string, TermValue | null>;
  disclaimer: string;
  /** One entry per selected channel. */
  messages: Partial<Record<Channel, MessageFormValue>>;
  eligibility: RuleFormValue[];
  audience: {
    segmentCode: string;
    channels: Channel[];
    controlGroupPercent: number;
    priority: number;
    valueScore: number | null;
    audienceCap: number | null;
  };
}

export const RULE_TYPES: readonly { value: RuleType; label: string; hint: string }[] = [
  { value: 'MIN_AGE', label: 'Minimum age', hint: 'e.g. 18' },
  { value: 'MAX_AGE', label: 'Maximum age', hint: 'e.g. 69' },
  { value: 'PROVINCE', label: 'Province', hint: 'e.g. ON, QC' },
  { value: 'LANGUAGE', label: 'Language', hint: 'EN or FR' },
  { value: 'SEGMENT', label: 'Segment', hint: 'e.g. MASS_RETAIL' },
  { value: 'MIN_TENURE_MONTHS', label: 'Minimum tenure (months)', hint: 'e.g. 6' },
  {
    value: 'CREDIT_SCORE_BAND',
    label: 'Credit score band',
    hint: 'e.g. GOOD, VERY_GOOD, EXCELLENT',
  },
  { value: 'INCOME_BAND', label: 'Income band', hint: 'e.g. 60K_100K, 100K_150K' },
  { value: 'HOLDS_ANY', label: 'Holds any of', hint: 'e.g. MTG, PL-LOAN' },
  { value: 'HOLDS_NONE', label: 'Holds none of', hint: 'e.g. CC-INFINITE' },
];

export const CHANNELS: readonly Channel[] = ['EMAIL', 'SMS', 'PUSH', 'DIRECT_MAIL'];

export function defaultRuleValues(type: RuleType): string {
  switch (type) {
    case 'MIN_AGE':
      return '18';
    case 'MAX_AGE':
      return '69';
    case 'MIN_TENURE_MONTHS':
      return '6';
    case 'PROVINCE':
      return 'ON';
    case 'LANGUAGE':
      return 'EN';
    case 'CREDIT_SCORE_BAND':
      return 'GOOD, VERY_GOOD, EXCELLENT';
    case 'SEGMENT':
    case 'INCOME_BAND':
    case 'HOLDS_ANY':
    case 'HOLDS_NONE':
      return '';
  }
}

export function emptyMessage(): MessageFormValue {
  return { subject: '', body: '' };
}

export function emptyOfferForm(): OfferFormValue {
  return {
    name: '',
    productCode: '',
    startDate: '',
    endDate: '',
    budgetCap: null,
    terms: {},
    disclaimer: '',
    messages: { EMAIL: emptyMessage() },
    eligibility: [],
    audience: {
      segmentCode: 'ALL',
      channels: ['EMAIL'],
      controlGroupPercent: 10,
      priority: 50,
      valueScore: 0,
      audienceCap: 100000,
    },
  };
}

export function splitValues(values: string): string[] {
  return values
    .split(',')
    .map((v) => v.trim())
    .filter((v) => v.length > 0);
}

function blankToNull(text: string | null | undefined): string | null {
  const trimmed = (text ?? '').trim();
  return trimmed.length > 0 ? trimmed : null;
}

export function toOfferRequest(value: OfferFormValue): OfferRequest {
  const terms: Record<string, TermValue> = {};
  for (const [name, term] of Object.entries(value.terms)) {
    if (term !== null && term !== '') {
      terms[name] = term;
    }
  }
  const messages: Partial<Record<Channel, Message>> = {};
  for (const channel of value.audience.channels) {
    const message = value.messages[channel] ?? emptyMessage();
    messages[channel] = { subject: blankToNull(message.subject), body: blankToNull(message.body) };
  }
  return {
    name: value.name.trim(),
    productCode: value.productCode,
    startDate: value.startDate,
    endDate: value.endDate,
    budgetCap: Number(value.budgetCap),
    terms,
    disclaimer: value.disclaimer.trim(),
    messages,
    eligibility: value.eligibility.map((rule) => ({
      type: rule.type,
      values: splitValues(rule.values),
    })),
    audience: {
      segmentCode: value.audience.segmentCode.trim(),
      channels: [...value.audience.channels],
      controlGroupPercent: Number(value.audience.controlGroupPercent),
      priority: Number(value.audience.priority),
      valueScore: Number(value.audience.valueScore),
      audienceCap: Number(value.audience.audienceCap),
    },
  };
}

export function toOfferForm(offer: Offer): OfferFormValue {
  const messages: Partial<Record<Channel, MessageFormValue>> = {};
  for (const channel of offer.audience.channels) {
    const message = offer.messages[channel];
    messages[channel] = { subject: message?.subject ?? '', body: message?.body ?? '' };
  }
  return {
    name: offer.name,
    productCode: offer.productCode,
    startDate: offer.startDate,
    endDate: offer.endDate,
    budgetCap: offer.budgetCap,
    terms: { ...offer.terms },
    disclaimer: offer.disclaimer,
    messages,
    eligibility: offer.eligibility.map((rule) => ({
      type: rule.type,
      values: rule.values.join(', '),
    })),
    audience: {
      segmentCode: offer.audience.segmentCode,
      channels: [...offer.audience.channels],
      controlGroupPercent: offer.audience.controlGroupPercent,
      priority: offer.audience.priority,
      valueScore: offer.audience.valueScore,
      audienceCap: offer.audience.audienceCap,
    },
  };
}

/** Adds days to an ISO date (yyyy-mm-dd) in UTC, so time zones never shift the result. */
export function addDays(isoDate: string, days: number): string {
  const date = new Date(`${isoDate}T00:00:00Z`);
  date.setUTCDate(date.getUTCDate() + days);
  return date.toISOString().slice(0, 10);
}
