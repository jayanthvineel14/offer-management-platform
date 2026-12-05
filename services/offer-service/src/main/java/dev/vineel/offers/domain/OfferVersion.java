package dev.vineel.offers.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

/** An immutable snapshot of an offer's content and audience. */
public record OfferVersion(
        UUID offerId,
        int version,
        OfferDraft draft,
        String contentHash,
        String editedBy,
        OffsetDateTime createdAt) {
}
