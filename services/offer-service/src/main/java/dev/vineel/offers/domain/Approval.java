package dev.vineel.offers.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

/** A sign-off bound to one version and to the hash of that version's content. */
public record Approval(
        UUID offerId,
        int version,
        String contentHash,
        String approvedBy,
        OffsetDateTime approvedAt) {
}
