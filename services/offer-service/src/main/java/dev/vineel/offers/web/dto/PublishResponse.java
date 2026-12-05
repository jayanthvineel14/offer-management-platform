package dev.vineel.offers.web.dto;

import dev.vineel.offers.application.PublishResult;
import dev.vineel.offers.domain.OfferStatus;

import java.util.UUID;

/** Body of the 202 returned by publish: the offer is PUBLISHING and an event is queued. */
public record PublishResponse(UUID offerId, int version, OfferStatus status, UUID eventId, String idempotencyKey) {

    public static PublishResponse from(PublishResult result) {
        return new PublishResponse(result.offer().id(), result.offer().currentVersion(), result.offer().status(),
                result.event().eventId(), result.event().idempotencyKey());
    }
}
