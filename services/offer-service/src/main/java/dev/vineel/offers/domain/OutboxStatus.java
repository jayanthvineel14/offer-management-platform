package dev.vineel.offers.domain;

/** Delivery state of an outbox event. */
public enum OutboxStatus {
    PENDING,
    SENT,
    DEAD_LETTERED
}
