import { ChannelLimit, Offer, Product } from '../core/models';
import { DecisionRun, EngineSummary } from '../core/decision-run-models';

/** Products and channel limits as the API returns them, trimmed to what the tests need. */
export const PRODUCTS: Product[] = [
  {
    code: 'CC-CASHBACK',
    name: 'Cashback Mastercard',
    type: 'CREDIT_CARD',
    typeLabel: 'Credit card',
    tier: 'STANDARD',
    minimumAge: 18,
    ageOfMajority: true,
    excludeIfHolds: [],
    requiresAnyOf: [],
    disclaimerPhrases: ['APR'],
    terms: [
      {
        name: 'introRate',
        label: 'Introductory purchase rate',
        type: 'DECIMAL',
        required: false,
        min: 0,
        max: 19.99,
        scale: 2,
        unit: '%',
        options: [],
      },
      {
        name: 'introRateMonths',
        label: 'Introductory period',
        type: 'INTEGER',
        required: false,
        min: 1,
        max: 12,
        scale: 0,
        unit: 'months',
        options: [],
      },
      {
        name: 'creditLimitMin',
        label: 'Minimum credit limit',
        type: 'INTEGER',
        required: true,
        min: 500,
        max: 15000,
        scale: 0,
        unit: '$',
        options: [],
      },
      {
        name: 'creditLimitMax',
        label: 'Maximum credit limit',
        type: 'INTEGER',
        required: true,
        min: 500,
        max: 15000,
        scale: 0,
        unit: '$',
        options: [],
      },
    ],
    constraints: [
      { kind: 'AT_MOST', field: 'creditLimitMin', other: 'creditLimitMax' },
      { kind: 'REQUIRES', field: 'introRate', other: 'introRateMonths' },
    ],
  },
  {
    code: 'GIC-TERM',
    name: 'Term GIC',
    type: 'DEPOSIT',
    typeLabel: 'Savings and GICs',
    tier: null,
    minimumAge: 18,
    ageOfMajority: false,
    excludeIfHolds: [],
    requiresAnyOf: [],
    disclaimerPhrases: ['CDIC'],
    terms: [
      {
        name: 'bonusRate',
        label: 'Bonus rate',
        type: 'DECIMAL',
        required: true,
        min: 0.05,
        max: 1.5,
        scale: 2,
        unit: '%',
        options: [],
      },
      {
        name: 'termMonths',
        label: 'Term',
        type: 'INTEGER',
        required: true,
        min: null,
        max: null,
        scale: 0,
        unit: 'months',
        options: ['6', '12', '18'],
      },
    ],
    constraints: [],
  },
];

export const CHANNEL_LIMITS: ChannelLimit[] = [
  {
    channel: 'EMAIL',
    subjectLabel: 'Subject line',
    subjectMax: 60,
    bodyMax: 2000,
    requiredText: '%%unsub_center_url%%',
    requiredTextPurpose: 'the unsubscribe link',
  },
  {
    channel: 'SMS',
    subjectLabel: null,
    subjectMax: 0,
    bodyMax: 160,
    requiredText: 'STOP',
    requiredTextPurpose: 'the opt-out keyword',
  },
  {
    channel: 'PUSH',
    subjectLabel: 'Title',
    subjectMax: 40,
    bodyMax: 120,
    requiredText: null,
    requiredTextPurpose: null,
  },
  {
    channel: 'DIRECT_MAIL',
    subjectLabel: 'Headline',
    subjectMax: 80,
    bodyMax: 2000,
    requiredText: null,
    requiredTextPurpose: null,
  },
];

export const CARD_DISCLAIMER =
  'The introductory rate applies for 6 months, then the standard purchase APR applies.';

export function offer(overrides: Partial<Offer> = {}): Offer {
  return {
    id: 'offer-1',
    status: 'APPROVED',
    version: 2,
    liveVersion: null,
    name: 'Spring Cashback',
    productCode: 'CC-CASHBACK',
    startDate: '2026-04-01',
    endDate: '2026-04-30',
    budgetCap: 250000,
    terms: { introRate: 1.99, introRateMonths: 6, creditLimitMin: 5000, creditLimitMax: 15000 },
    disclaimer: CARD_DISCLAIMER,
    messages: {
      EMAIL: { subject: 'Spring offer', body: 'Apply now. %%unsub_center_url%%' },
    },
    eligibility: [{ type: 'PROVINCE', values: ['ON', 'QC'] }],
    audience: {
      segmentCode: 'MASS_RETAIL',
      channels: ['EMAIL'],
      controlGroupPercent: 10,
      priority: 50,
      valueScore: 120,
      audienceCap: 250000,
    },
    contentHash: 'abc',
    lastEditedBy: 'alice.analyst',
    createdBy: 'alice.analyst',
    approval: {
      version: 2,
      contentHash: 'abc',
      approvedBy: 'bob.approver',
      approvedAt: '2026-03-02T10:00:00Z',
    },
    allowedActions: ['EDIT', 'PUBLISH'],
    createdAt: '2026-03-01T10:00:00Z',
    updatedAt: '2026-03-02T10:00:00Z',
    ...overrides,
  };
}

export const RUN_OFFER_ID = '00000000-0000-4000-8000-00000000000a';

/** A trimmed copy of the decision engine's golden summary.json for one offer. */
export function engineSummary(): EngineSummary {
  return {
    snapshot: { asOf: '2026-03-30', rows: 27, invalidRows: 1 },
    offers: [
      {
        offerId: RUN_OFFER_ID,
        productCode: 'CC-TRAVEL',
        evaluated: 27,
        stages: [
          {
            stage: 'HARD_EXCLUSION',
            dropped: 6,
            remaining: 21,
            reasons: { DECEASED: 1, DO_NOT_CONTACT: 1, BANKRUPTCY: 1, DELINQUENT: 3 },
          },
          { stage: 'CONSENT', dropped: 4, remaining: 17, reasons: { NO_CONSENT: 4 } },
          {
            stage: 'PRODUCT_HOLDING',
            dropped: 3,
            remaining: 14,
            reasons: { ALREADY_HOLDS: 2, CONFLICTING_PRODUCT: 1, MISSING_REQUIRED_PRODUCT: 0 },
          },
          { stage: 'ELIGIBILITY', dropped: 2, remaining: 12, reasons: { INELIGIBLE: 2 } },
        ],
        eligibilityClauses: [{ clause: 'creditScoreBand at least GOOD', failed: 2 }],
        channels: [
          { channel: 'EMAIL', audience: 4, dropped: { NO_CONSENT: 5 } },
          { channel: 'SMS', audience: 4, dropped: { NO_CONSENT: 8 } },
        ],
        controlGroup: 0,
        audience: 7,
      },
    ],
    totals: { customers: 27, contacts: 12, controlGroupRows: 1 },
  };
}

export function decisionRun(overrides: Partial<DecisionRun> = {}): DecisionRun {
  return {
    id: 'run-1',
    status: 'AWAITING_APPROVAL',
    sendDate: '2026-04-01',
    campaignSalt: '2026-04',
    requestedBy: 'alice.analyst',
    requestedAt: '2026-03-31T09:00:00Z',
    manifestSha256: 'ddacff24ae93d54d9d390c6bea952bd66ab3e665cc6484083d71364abf433489',
    claimedAt: '2026-03-31T09:00:05Z',
    approvedBy: null,
    approvedAt: null,
    failureReason: null,
    driftBreached: false,
    offers: [
      {
        offerId: RUN_OFFER_ID,
        version: 3,
        contentHash: 'aaaa',
        name: 'Travel Rewards Card',
        productCode: 'CC-TRAVEL',
        channels: ['EMAIL', 'SMS'],
      },
    ],
    guardrails: [
      {
        code: 'OFFER_UNCHANGED',
        outcome: 'PASS',
        offerId: RUN_OFFER_ID,
        channel: null,
        detail: 'version 3 is still the approved live version',
      },
    ],
    audiences: [
      {
        offerId: RUN_OFFER_ID,
        channel: 'EMAIL',
        fileName: `audience-${RUN_OFFER_ID}-EMAIL.csv`,
        rowCount: 4,
        previousRowCount: null,
        status: 'PENDING',
        expectedRows: null,
        acceptedRows: null,
        lastError: null,
        updatedAt: '2026-03-31T09:01:00Z',
      },
      {
        offerId: RUN_OFFER_ID,
        channel: 'SMS',
        fileName: `audience-${RUN_OFFER_ID}-SMS.csv`,
        rowCount: 4,
        previousRowCount: null,
        status: 'PENDING',
        expectedRows: null,
        acceptedRows: null,
        lastError: null,
        updatedAt: '2026-03-31T09:01:00Z',
      },
    ],
    responses: [],
    summary: engineSummary(),
    allowedActions: ['APPROVE_DELIVERY', 'CANCEL'],
    updatedAt: '2026-03-31T09:01:00Z',
    ...overrides,
  };
}
