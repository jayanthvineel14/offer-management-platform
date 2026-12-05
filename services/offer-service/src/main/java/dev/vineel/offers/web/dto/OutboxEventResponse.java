package dev.vineel.offers.web.dto;

import com.fasterxml.jackson.annotation.JsonRawValue;
import dev.vineel.offers.domain.OutboxEvent;
import dev.vineel.offers.domain.OutboxStatus;

import java.time.OffsetDateTime;
import java.util.UUID;

/** An outbox event as the relay sees it. The payload is embedded as JSON, not as a string. */
public record OutboxEventResponse(
        UUID eventId,
        String eventType,
        UUID offerId,
        int offerVersion,
        String idempotencyKey,
        OutboxStatus status,
        int attempts,
        String lastError,
        String requestId,
        @JsonRawValue String payload,
        OffsetDateTime createdAt) {

    public static OutboxEventResponse from(OutboxEvent e) {
        return new OutboxEventResponse(e.eventId(), e.eventType(), e.offerId(), e.offerVersion(), e.idempotencyKey(),
                e.status(), e.attempts(), e.lastError(), e.requestId(), e.payload(), e.createdAt());
    }
}
