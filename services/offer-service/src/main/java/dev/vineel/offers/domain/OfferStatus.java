package dev.vineel.offers.domain;

/**
 * Lifecycle of an offer. {@code PUBLISHING} means the publish event is in the
 * outbox and the relay has not yet confirmed delivery to Marketing Cloud.
 */
public enum OfferStatus {
    DRAFT,
    PENDING_APPROVAL,
    APPROVED,
    PUBLISHING,
    LIVE,
    SYNC_FAILED
}
