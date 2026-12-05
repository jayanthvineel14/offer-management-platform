package dev.vineel.offers.web.dto;

import jakarta.validation.constraints.Min;

/** Optional body of POST /internal/outbox/{eventId}/ack: rows Marketing Cloud holds for an audience delivery. */
public record AckRequest(@Min(0) Long acceptedRows) {
}
