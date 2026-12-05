package dev.vineel.offers.domain.decisioning;

import java.time.OffsetDateTime;
import java.util.UUID;

/** One response event. {@code productCode} is resolved from the offer when the event is stored. */
public record ResponseEvent(
        String eventId,
        String customerKey,
        String channel,
        ResponseType type,
        OffsetDateTime occurredAt,
        UUID offerId,
        UUID runId,
        String productCode) {
}
