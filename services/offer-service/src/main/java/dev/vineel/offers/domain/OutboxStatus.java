package dev.vineel.offers.domain;

/** Delivery state of an outbox event. */
public enum OutboxStatus {
    PENDING,
    SENT,
    DEAD_LETTERED,
    /** Withdrawn before delivery, for example because another audience of the same run failed. */
    CANCELLED
}
