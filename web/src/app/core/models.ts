export type OfferStatus =
  'DRAFT' | 'PENDING_APPROVAL' | 'APPROVED' | 'PUBLISHING' | 'LIVE' | 'SYNC_FAILED';

export type OfferAction = 'EDIT' | 'SUBMIT' | 'APPROVE' | 'PUBLISH';

export type RuleType = 'SEGMENT' | 'MIN_AGE' | 'PROVINCE' | 'MIN_TENURE_MONTHS';

export type Channel = 'EMAIL' | 'SMS' | 'PUSH' | 'IN_APP';

export interface EligibilityRule {
  type: RuleType;
  values: string[];
}

export interface Audience {
  segmentCode: string;
  channels: Channel[];
  controlGroupPercent: number;
}

/** Body of POST/PUT /api/v1/offers. */
export interface OfferRequest {
  name: string;
  productCode: string;
  discountPercent: number;
  startDate: string;
  endDate: string;
  budgetCap: number;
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

export interface Product {
  code: string;
  name: string;
  maxDiscountPercent: number;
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
