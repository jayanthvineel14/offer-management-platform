package dev.vineel.offers.domain;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

/** The current version of an offer, reduced to what lists and overlap checks need. */
public record OfferSummary(
        UUID id,
        String name,
        String productCode,
        LocalDate startDate,
        LocalDate endDate,
        OfferStatus status,
        int version,
        OffsetDateTime updatedAt) {
}
