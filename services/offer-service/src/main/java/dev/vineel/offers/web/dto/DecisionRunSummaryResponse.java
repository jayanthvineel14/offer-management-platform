package dev.vineel.offers.web.dto;

import dev.vineel.offers.domain.decisioning.DecisionRun;
import dev.vineel.offers.domain.decisioning.DecisionRunStatus;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

/** A run as listed: no manifest, summary or audiences. */
public record DecisionRunSummaryResponse(UUID id, DecisionRunStatus status, LocalDate sendDate, String campaignSalt,
                                         String requestedBy, OffsetDateTime requestedAt, String approvedBy,
                                         boolean driftBreached, String failureReason, OffsetDateTime updatedAt) {

    public static DecisionRunSummaryResponse from(DecisionRun r) {
        return new DecisionRunSummaryResponse(r.id(), r.status(), r.sendDate(), r.campaignSalt(), r.requestedBy(),
                r.requestedAt(), r.approvedBy(), r.driftBreached(), r.failureReason(), r.updatedAt());
    }
}
