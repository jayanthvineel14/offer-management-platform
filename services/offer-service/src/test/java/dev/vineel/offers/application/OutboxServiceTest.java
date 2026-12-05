package dev.vineel.offers.application;

import dev.vineel.offers.Fixtures;
import dev.vineel.offers.domain.OfferStatus;
import dev.vineel.offers.domain.OfferValidator;
import dev.vineel.offers.domain.OutboxEvent;
import dev.vineel.offers.domain.OutboxStatus;
import dev.vineel.offers.domain.ProductCatalog;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OutboxServiceTest {

    @Test
    void routesPublishedOffersToTheOfferAndRejectsUnknownEvents() {
        InMemoryOfferRepository offers = new InMemoryOfferRepository();
        InMemoryOutboxRepository outbox = new InMemoryOutboxRepository();
        TransactionRunner direct = new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        Clock clock = Clock.fixed(Instant.parse("2026-03-01T09:00:00Z"), ZoneOffset.UTC);
        OfferService offerService = new OfferService(offers, outbox, direct, clock,
                new OfferValidator(ProductCatalog.defaultCatalog()), 3);
        OutboxService service = new OutboxService(outbox, offerService, null);

        UUID id = offerService.create(Fixtures.draft(), "alice.analyst").offer().id();
        offerService.submit(id, "alice.analyst");
        offerService.approve(id, "bob.approver");
        OutboxEvent event = offerService.publish(id, "\"1\"", "alice.analyst", null).event();

        assertEquals(1, service.pending(10).size());
        assertEquals(OutboxStatus.SENT, service.acknowledge(event.eventId(), null).status());
        assertEquals(OfferStatus.LIVE, offerService.get(id).offer().status());

        OutboxEvent odd = new OutboxEvent(UUID.randomUUID(), "something.else", id, 1, "odd", "{}", OutboxStatus.PENDING, 0,
                null, null, event.createdAt(), event.createdAt());
        outbox.insert(odd);
        assertEquals("unknown_event_type",
                assertThrows(ConflictException.class, () -> service.acknowledge(odd.eventId(), null)).code());
        assertThrows(NotFoundException.class, () -> service.recordFailure(UUID.randomUUID(), "x", 1, false));
    }
}
