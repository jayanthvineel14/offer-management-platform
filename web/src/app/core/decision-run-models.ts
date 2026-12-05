import { Channel } from './models';

export type DecisionRunStatus =
  | 'REQUESTED'
  | 'RUNNING'
  | 'AWAITING_APPROVAL'
  | 'BLOCKED'
  | 'DELIVERING'
  | 'DELIVERED'
  | 'FAILED'
  | 'REJECTED'
  | 'CANCELLED';

export type GuardrailOutcome = 'PASS' | 'NEEDS_SECOND_APPROVAL' | 'FAIL';

export type AudienceStatus =
  'PENDING' | 'QUEUED' | 'DELIVERED' | 'FAILED' | 'CANCELLED' | 'SKIPPED';

export type ResponseType = 'SENT' | 'OPENED' | 'CLICKED' | 'APPLIED' | 'UNSUBSCRIBED';

export interface GuardrailResult {
  code: string;
  outcome: GuardrailOutcome;
  offerId: string | null;
  channel: Channel | null;
  detail: string;
}

export interface RunOffer {
  offerId: string;
  version: number;
  contentHash: string;
  name: string | null;
  productCode: string | null;
  channels: Channel[];
}

export interface RunAudience {
  offerId: string;
  channel: Channel;
  fileName: string;
  rowCount: number;
  previousRowCount: number | null;
  status: AudienceStatus;
  expectedRows: number | null;
  acceptedRows: number | null;
  lastError: string | null;
  updatedAt: string;
}

export interface ResponseCount {
  offerId: string | null;
  channel: Channel;
  type: ResponseType;
  count: number;
}

/** One stage of an offer's funnel in the engine's summary. */
export interface FunnelStage {
  stage: string;
  dropped: number;
  remaining: number;
  reasons: Record<string, number>;
}

export interface OfferFunnel {
  offerId: string;
  productCode: string;
  evaluated: number;
  stages: FunnelStage[];
  eligibilityClauses: { clause: string; failed: number }[];
  channels: { channel: Channel; audience: number; dropped: Record<string, number> }[];
  controlGroup: number;
  audience: number;
}

/** The decision engine's summary.json, as far as the web app reads it. */
export interface EngineSummary {
  snapshot: { asOf: string; rows: number; invalidRows: number };
  offers: OfferFunnel[];
  totals: { customers: number; contacts: number; controlGroupRows: number };
}

export interface DecisionRun {
  id: string;
  status: DecisionRunStatus;
  sendDate: string;
  campaignSalt: string;
  requestedBy: string;
  requestedAt: string;
  manifestSha256: string;
  claimedAt: string | null;
  approvedBy: string | null;
  approvedAt: string | null;
  failureReason: string | null;
  driftBreached: boolean;
  offers: RunOffer[];
  guardrails: GuardrailResult[];
  audiences: RunAudience[];
  responses: ResponseCount[];
  summary: EngineSummary | null;
  allowedActions: ('APPROVE_DELIVERY' | 'CANCEL')[];
  updatedAt: string;
}

export interface DecisionRunSummary {
  id: string;
  status: DecisionRunStatus;
  sendDate: string;
  campaignSalt: string;
  requestedBy: string;
  requestedAt: string;
  approvedBy: string | null;
  driftBreached: boolean;
  failureReason: string | null;
  updatedAt: string;
}

export interface DecisionRunRequest {
  offerIds: string[];
  sendDate: string;
  campaignSalt: string | null;
}

/** Statuses in which a run changes without anyone acting, so screens keep polling. */
export function isRunInFlight(status: DecisionRunStatus): boolean {
  return status === 'REQUESTED' || status === 'RUNNING' || status === 'DELIVERING';
}

/** How often a screen refreshes a run while the engine decides or sync-worker delivers. */
export const RUN_POLL_MS = 2000;
