package dev.vineel.offers.domain.decisioning;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A request to decide which customers receive a set of approved offers on a
 * send date. The manifest and its SHA-256 are fixed when the run is
 * requested; the engine's result must echo that hash.
 */
public record DecisionRun(
        UUID id,
        DecisionRunStatus status,
        LocalDate sendDate,
        String campaignSalt,
        String requestedBy,
        OffsetDateTime requestedAt,
        String manifestJson,
        String manifestSha256,
        String summaryJson,
        List<GuardrailResult> guardrails,
        boolean driftBreached,
        OffsetDateTime claimedAt,
        String approvedBy,
        OffsetDateTime approvedAt,
        String failureReason,
        OffsetDateTime updatedAt) {

    public DecisionRun {
        guardrails = guardrails == null ? List.of() : List.copyOf(guardrails);
    }

    public static DecisionRun requested(UUID id, LocalDate sendDate, String salt, String user, String manifestJson,
                                        String manifestSha256, OffsetDateTime now) {
        return new DecisionRun(id, DecisionRunStatus.REQUESTED, sendDate, salt, user, now, manifestJson, manifestSha256,
                null, List.of(), false, null, null, null, null, now);
    }

    public DecisionRun claimed(OffsetDateTime now) {
        return new DecisionRun(id, DecisionRunStatus.RUNNING, sendDate, campaignSalt, requestedBy, requestedAt,
                manifestJson, manifestSha256, summaryJson, guardrails, driftBreached, now, approvedBy, approvedAt,
                failureReason, now);
    }

    public DecisionRun completed(DecisionRunStatus next, String summary, List<GuardrailResult> results, boolean drift,
                                 OffsetDateTime now) {
        return new DecisionRun(id, next, sendDate, campaignSalt, requestedBy, requestedAt, manifestJson, manifestSha256,
                summary, results, drift, claimedAt, approvedBy, approvedAt, failureReason, now);
    }

    public DecisionRun approved(DecisionRunStatus next, String approver, OffsetDateTime now) {
        return new DecisionRun(id, next, sendDate, campaignSalt, requestedBy, requestedAt, manifestJson, manifestSha256,
                summaryJson, guardrails, driftBreached, claimedAt, approver, now, failureReason, now);
    }

    public DecisionRun ended(DecisionRunStatus next, String reason, OffsetDateTime now) {
        return new DecisionRun(id, next, sendDate, campaignSalt, requestedBy, requestedAt, manifestJson, manifestSha256,
                summaryJson, guardrails, driftBreached, claimedAt, approvedBy, approvedAt, reason, now);
    }

    public DecisionRun withStatus(DecisionRunStatus next, OffsetDateTime now) {
        return ended(next, failureReason, now);
    }
}
