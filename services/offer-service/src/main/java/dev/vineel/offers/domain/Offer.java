package dev.vineel.offers.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * The mutable head of an offer: its status and which immutable version is
 * current. {@code liveVersion} is the version last confirmed in Marketing
 * Cloud, which can lag behind {@code currentVersion} while an edit is in review.
 */
public record Offer(
        UUID id,
        OfferStatus status,
        int currentVersion,
        Integer liveVersion,
        String createdBy,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static Offer create(UUID id, String user, OffsetDateTime now) {
        return new Offer(id, OfferStatus.DRAFT, 1, null, user, now, now);
    }

    /** Applies a state change that keeps the current version. */
    public Offer apply(OfferAction action, OffsetDateTime now) {
        if (action == OfferAction.EDIT) {
            throw new IllegalArgumentException("Use nextVersion for edits");
        }
        OfferStatus next = OfferStateMachine.transition(status, action);
        Integer live = action == OfferAction.CONFIRM_SYNC ? Integer.valueOf(currentVersion) : liveVersion;
        return new Offer(id, next, currentVersion, live, createdBy, createdAt, now);
    }

    /** An edit: back to DRAFT on a new version. */
    public Offer nextVersion(OffsetDateTime now) {
        OfferStatus next = OfferStateMachine.transition(status, OfferAction.EDIT);
        return new Offer(id, next, currentVersion + 1, liveVersion, createdBy, createdAt, now);
    }
}
