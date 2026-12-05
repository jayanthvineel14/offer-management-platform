export type OfferStatus =
  'DRAFT' | 'PENDING_APPROVAL' | 'APPROVED' | 'PUBLISHING' | 'LIVE' | 'SYNC_FAILED';

export type OfferAction = 'EDIT' | 'SUBMIT' | 'APPROVE' | 'PUBLISH';

export type RuleType =
  | 'SEGMENT'
  | 'MIN_AGE'
  | 'MAX_AGE'
  | 'PROVINCE'
  | 'MIN_TENURE_MONTHS'
  | 'LANGUAGE'
  | 'CREDIT_SCORE_BAND'
  | 'INCOME_BAND'
  | 'HOLDS_ANY'
  | 'HOLDS_NONE';

export type Channel = 'EMAIL' | 'SMS' | 'PUSH' | 'DIRECT_MAIL';

export interface EligibilityRule {
  type: RuleType;
  values: string[];
}

export interface Audience {
  segmentCode: string;
  channels: Channel[];
  controlGroupPercent: number;
  priority: number;
  valueScore: number;
  audienceCap: number;
}

export type TermValue = number | string | boolean;

/** One channel's message. SMS has no subject. */
export interface Message {
  subject: string | null;
  body: string | null;
}

/** Body of POST/PUT /api/v1/offers. Terms follow the selected product's schema. */
export interface OfferRequest {
  name: string;
  productCode: string;
  startDate: string;
  endDate: string;
  budgetCap: number;
  terms: Record<string, TermValue>;
  disclaimer: string;
  messages: Partial<Record<Channel, Message>>;
  eligibility: EligibilityRule[];
  audience: Audience;
}

export interface Approval {
  version: number;
  contentHash: string;
  approvedBy: string;
  approvedAt: string;
}

export interface Offer extends OfferRequest {
  id: string;
  status: OfferStatus;
  version: number;
  liveVersion: number | null;
  contentHash: string;
  lastEditedBy: string;
  createdBy: string;
  approval: Approval | null;
  allowedActions: OfferAction[];
  createdAt: string;
  updatedAt: string;
}

export interface OfferSummary {
  id: string;
  name: string;
  productCode: string;
  startDate: string;
  endDate: string;
  status: OfferStatus;
  version: number;
  updatedAt: string;
}

export type TermType = 'DECIMAL' | 'INTEGER' | 'CHOICE' | 'BOOLEAN';

/** One field of a product's terms schema. */
export interface TermField {
  name: string;
  label: string;
  type: TermType;
  required: boolean;
  min: number | null;
  max: number | null;
  scale: number;
  unit: string | null;
  /** Allowed values for INTEGER and CHOICE fields; empty when any value in range is allowed. */
  options: string[];
}

export interface TermConstraint {
  kind: 'AT_MOST' | 'REQUIRES';
  field: string;
  other: string;
}

export interface Product {
  code: string;
  name: string;
  type: string;
  typeLabel: string;
  tier: string | null;
  minimumAge: number;
  ageOfMajority: boolean;
  excludeIfHolds: string[];
  requiresAnyOf: string[];
  /** Words the legal disclaimer must contain for this product. */
  disclaimerPhrases: string[];
  terms: TermField[];
  constraints: TermConstraint[];
}

/** Content limits of a channel. A subjectMax of 0 means the channel has no subject. */
export interface ChannelLimit {
  channel: Channel;
  subjectLabel: string | null;
  subjectMax: number;
  bodyMax: number;
  requiredText: string | null;
  requiredTextPurpose: string | null;
}

export interface OverlapQuery {
  productCode: string;
  startDate: string;
  endDate: string;
  excludeOfferId?: string | null;
}

export interface OverlapResult {
  overlapping: boolean;
  conflicts: OfferSummary[];
}

export interface PublishResponse {
  offerId: string;
  version: number;
  status: OfferStatus;
  eventId: string;
  idempotencyKey: string;
}

/** RFC 7807 problem details as returned by offer-service. */
export interface ProblemDetails {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  code?: string;
  requestId?: string;
  errors?: { field: string; message: string }[];
}
