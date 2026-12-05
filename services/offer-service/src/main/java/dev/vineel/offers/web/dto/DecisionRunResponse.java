package dev.vineel.offers.web.dto;

import com.fasterxml.jackson.annotation.JsonRawValue;
import dev.vineel.offers.application.decisioning.DecisionRunDetails;
import dev.vineel.offers.application.decisioning.ResponseRepository;
import dev.vineel.offers.domain.decisioning.AudienceStatus;
import dev.vineel.offers.domain.decisioning.DecisionRun;
import dev.vineel.offers.domain.decisioning.DecisionRunStatus;
import dev.vineel.offers.domain.decisioning.GuardrailResult;
import dev.vineel.offers.domain.decisioning.RunAudience;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A run with everything the web app shows: bound offers, guardrails,
 * audiences and their delivery state, responses, and the engine's summary
 * (funnel by stage and reason) embedded as JSON.
 */
public record DecisionRunResponse(
        UUID id,
        DecisionRunStatus status,
        LocalDate sendDate,
        String campaignSalt,
        String requestedBy,
        OffsetDateTime requestedAt,
        String manifestSha256,
        OffsetDateTime claimedAt,
        String approvedBy,
        OffsetDateTime approvedAt,
        String failureReason,
        boolean driftBreached,
        List<DecisionRunDetails.OfferView> offers,
        List<GuardrailResult> guardrails,
        List<Audience> audiences,
        List<ResponseRepository.ResponseCount> responses,
        @JsonRawValue String summary,
        List<String> allowedActions,
        OffsetDateTime updatedAt) {

    public record Audience(UUID offerId, String channel, String fileName, long rowCount, Long previousRowCount,
                           AudienceStatus status, Long expectedRows, Long acceptedRows, String lastError,
                           OffsetDateTime updatedAt) {

        static Audience from(RunAudience a) {
            return new Audience(a.offerId(), a.channel(), a.fileName(), a.rowCount(), a.previousRowCount(), a.status(),
                    a.expectedRows(), a.acceptedRows(), a.lastError(), a.updatedAt());
        }
    }

    public static DecisionRunResponse from(DecisionRunDetails details) {
        DecisionRun r = details.run();
        List<String> actions = new ArrayList<>();
        if (r.status() == DecisionRunStatus.AWAITING_APPROVAL) {
            actions.add("APPROVE_DELIVERY");
        }
        if (r.status().cancellable()) {
            actions.add("CANCEL");
        }
        return new DecisionRunResponse(r.id(), r.status(), r.sendDate(), r.campaignSalt(), r.requestedBy(),
                r.requestedAt(), r.manifestSha256(), r.claimedAt(), r.approvedBy(), r.approvedAt(), r.failureReason(),
                r.driftBreached(), details.offers(), r.guardrails(),
                details.audiences().stream().map(Audience::from).toList(), details.responses(), r.summaryJson(),
                actions, r.updatedAt());
    }
}
