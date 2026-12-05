package dev.vineel.offers.domain.decisioning;

/** Delivery state of one offer/channel audience of a run. */
public enum AudienceStatus {
    /** Decided, waiting for delivery approval. */
    PENDING,
    /** Approved; a delivery event is in the outbox. */
    QUEUED,
    DELIVERED,
    FAILED,
    /** Stopped because another audience of the run failed, or the run was cancelled. */
    CANCELLED,
    /** No customers were selected, so there was nothing to send. */
    SKIPPED
}
