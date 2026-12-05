package dev.vineel.offers.application.decisioning;

import dev.vineel.offers.Fixtures;
import dev.vineel.offers.application.InMemoryOfferRepository;
import dev.vineel.offers.application.InMemoryOutboxRepository;
import dev.vineel.offers.application.OfferService;
import dev.vineel.offers.application.TransactionRunner;
import dev.vineel.offers.application.ValidationException;
import dev.vineel.offers.domain.OfferValidator;
import dev.vineel.offers.domain.ProductCatalog;
import dev.vineel.offers.domain.Violation;
import dev.vineel.offers.domain.decisioning.ResponseEvent;
import dev.vineel.offers.domain.decisioning.ResponseType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResponseServiceTest {

    private static final OffsetDateTime T = OffsetDateTime.parse("2026-04-02T10:00:00Z");

    private InMemoryResponseRepository responses;
    private ResponseService service;
    private UUID offerId;

    @BeforeEach
    void setUp() {
        InMemoryOfferRepository offers = new InMemoryOfferRepository();
        TransactionRunner direct = new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        Clock clock = Clock.fixed(Instant.parse("2026-04-02T12:00:00Z"), ZoneOffset.UTC);
        OfferService offerService = new OfferService(offers, new InMemoryOutboxRepository(), direct, clock,
                new OfferValidator(ProductCatalog.defaultCatalog()), 3);
        offerId = offerService.create(Fixtures.draft(), "alice.analyst").offer().id();
        responses = new InMemoryResponseRepository();
        service = new ResponseService(responses, offers, direct, clock);
    }

    private ResponseService.Incoming event(String id, String key, String channel, ResponseType type, UUID offer) {
        return new ResponseService.Incoming(id, key, channel, type, T, offer, null);
    }

    @Test
    void storesEachEventOnceAndWithdrawsConsentOnUnsubscribe() {
        List<ResponseService.Incoming> batch = List.of(
                event("mc-1", "k1", "EMAIL", ResponseType.SENT, offerId),
                event("mc-2", "k1", "EMAIL", ResponseType.OPENED, offerId),
                event("mc-3", "k1", "SMS", ResponseType.UNSUBSCRIBED, null));
        assertEquals(new ResponseService.IngestResult(3, 0), service.ingest(batch));
        assertEquals(new ResponseService.IngestResult(0, 3), service.ingest(batch), "a replayed batch changes nothing");
        assertEquals(3, responses.events.size());
        assertEquals(List.of(new ResponseRepository.Revocation("k1", "SMS", T)), responses.revocations());
    }

    @Test
    void sendsAndApplicationsCarryTheProductOfTheirOffer() {
        service.ingest(List.of(event("mc-9", "k2", "EMAIL", ResponseType.APPLIED, offerId)));
        ResponseEvent stored = responses.events.get(0);
        assertEquals("CC-CASHBACK", stored.productCode());
    }

    @Test
    void reportsEveryInvalidEventByItsIndex() {
        ValidationException e = assertThrows(ValidationException.class, () -> service.ingest(List.of(
                event("ok-1", "k1", "EMAIL", ResponseType.OPENED, null),
                event("bad id", "k 2", "FAX", null, null),
                event("ok-3", "k3", "SMS", ResponseType.SENT, null),
                event("ok-4", "k4", "SMS", ResponseType.CLICKED, UUID.randomUUID()),
                new ResponseService.Incoming("ok-5", "k5", "EMAIL", ResponseType.SENT, T.plusDays(1), offerId, null))));
        assertEquals(List.of(
                "events[1].eventId", "events[1].customerKey", "events[1].channel", "events[1].type",
                "events[2].offerId", "events[3].offerId", "events[4].occurredAt"),
                e.violations().stream().map(Violation::field).toList());
        assertTrue(responses.events.isEmpty(), "nothing is stored when any event is invalid");
        assertEquals("events", assertThrows(ValidationException.class, () -> service.ingest(List.of()))
                .violations().get(0).field());
    }
}
