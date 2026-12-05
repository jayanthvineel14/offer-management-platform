package dev.vineel.offers.web.dto;

import dev.vineel.offers.domain.OfferStatus;
import dev.vineel.offers.domain.OfferSummary;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

public record OfferSummaryResponse(
        UUID id,
        String name,
        String productCode,
        LocalDate startDate,
        LocalDate endDate,
        OfferStatus status,
        int version,
        OffsetDateTime updatedAt) {

    public static OfferSummaryResponse from(OfferSummary s) {
        return new OfferSummaryResponse(s.id(), s.name(), s.productCode(), s.startDate(), s.endDate(),
                s.status(), s.version(), s.updatedAt());
    }
}
