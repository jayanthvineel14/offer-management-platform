package dev.vineel.offers.application;

import dev.vineel.offers.application.decisioning.DecisionRunService;
import dev.vineel.offers.domain.OutboxEvent;

import java.util.List;
import java.util.UUID;

/**
 * The relay's view of the outbox. Acknowledgements and failures are routed by
 * event type: published offers settle the offer, audience deliveries settle
 * their decision run.
 */
public final class OutboxService {

    private final OutboxRepository outbox;
    private final OfferService offers;
    private final DecisionRunService runs;

    public OutboxService(OutboxRepository outbox, OfferService offers, DecisionRunService runs) {
        this.outbox = outbox;
        this.offers = offers;
        this.runs = runs;
    }

    public List<OutboxEvent> pending(int limit) {
        return offers.pendingEvents(limit);
    }

    public OutboxEvent acknowledge(UUID eventId, Long acceptedRows) {
        return switch (typeOf(eventId)) {
            case OfferService.EVENT_OFFER_PUBLISHED -> offers.acknowledge(eventId);
            case DecisionRunService.EVENT_AUDIENCE_DELIVERY -> runs.acknowledgeDelivery(eventId, acceptedRows);
            default -> throw unknownType(eventId);
        };
    }

    public OutboxEvent recordFailure(UUID eventId, String reason, int attempts, boolean permanent) {
        return switch (typeOf(eventId)) {
            case OfferService.EVENT_OFFER_PUBLISHED -> offers.recordFailure(eventId, reason, attempts, permanent);
            case DecisionRunService.EVENT_AUDIENCE_DELIVERY -> runs.recordDeliveryFailure(eventId, reason, attempts, permanent);
            default -> throw unknownType(eventId);
        };
    }

    private String typeOf(UUID eventId) {
        return outbox.find(eventId)
                .map(OutboxEvent::eventType)
                .orElseThrow(() -> new NotFoundException("Outbox event " + eventId + " not found"));
    }

    private static ConflictException unknownType(UUID eventId) {
        return new ConflictException("unknown_event_type", "Outbox event " + eventId + " has an unknown type");
    }
}
