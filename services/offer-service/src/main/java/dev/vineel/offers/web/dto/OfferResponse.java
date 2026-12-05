package dev.vineel.offers.web.dto;

import dev.vineel.offers.application.OfferDetails;
import dev.vineel.offers.domain.Audience;
import dev.vineel.offers.domain.EligibilityRule;
import dev.vineel.offers.domain.Message;
import dev.vineel.offers.domain.Offer;
import dev.vineel.offers.domain.OfferAction;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferStateMachine;
import dev.vineel.offers.domain.OfferStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * An offer with its current version. Content fields are flat so the UI can
 * patch them straight into its form. {@code allowedActions} lets the UI show
 * only the buttons the state machine permits.
 */
public record OfferResponse(
        UUID id,
        OfferStatus status,
        int version,
        Integer liveVersion,
        String name,
        String productCode,
        LocalDate startDate,
        LocalDate endDate,
        BigDecimal budgetCap,
        Map<String, Object> terms,
        String disclaimer,
        Map<String, Message> messages,
        List<EligibilityRule> eligibility,
        Audience audience,
        String contentHash,
        String lastEditedBy,
        String createdBy,
        ApprovalResponse approval,
        List<OfferAction> allowedActions,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static OfferResponse from(OfferDetails details) {
        Offer offer = details.offer();
        OfferContent c = details.version().draft().content();
        return new OfferResponse(
                offer.id(),
                offer.status(),
                offer.currentVersion(),
                offer.liveVersion(),
                c.name(),
                c.productCode(),
                c.startDate(),
                c.endDate(),
                c.budgetCap(),
                c.terms(),
                c.disclaimer(),
                c.messages(),
                c.eligibility(),
                details.version().draft().audience(),
                details.version().contentHash(),
                details.version().editedBy(),
                offer.createdBy(),
                ApprovalResponse.from(details.approval()),
                OfferStateMachine.userActions(offer.status()),
                offer.createdAt(),
                offer.updatedAt());
    }
}
