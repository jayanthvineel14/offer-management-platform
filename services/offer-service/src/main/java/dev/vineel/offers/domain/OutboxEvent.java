package dev.vineel.offers.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * A row in the transactional outbox. It is written in the same transaction as
 * the state change it announces and relayed to Marketing Cloud afterwards.
 */
public record OutboxEvent(
        UUID eventId,
        String eventType,
        UUID offerId,
        int offerVersion,
        String idempotencyKey,
        String payload,
        OutboxStatus status,
        int attempts,
        String lastError,
        String requestId,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static String idempotencyKey(UUID offerId, int version) {
        return offerId + ":" + version;
    }

    public OutboxEvent markSent(OffsetDateTime now) {
        return new OutboxEvent(eventId, eventType, offerId, offerVersion, idempotencyKey, payload,
                OutboxStatus.SENT, attempts, lastError, requestId, createdAt, now);
    }

    public OutboxEvent recordFailure(OutboxStatus newStatus, int totalAttempts, String error, OffsetDateTime now) {
        return new OutboxEvent(eventId, eventType, offerId, offerVersion, idempotencyKey, payload,
                newStatus, totalAttempts, error, requestId, createdAt, now);
    }
}
