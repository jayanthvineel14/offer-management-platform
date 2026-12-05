package dev.vineel.offers.application;

import dev.vineel.offers.Fixtures;
import dev.vineel.offers.domain.ContentHasher;
import dev.vineel.offers.domain.InvalidTransitionException;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferDraft;
import dev.vineel.offers.domain.OfferStatus;
import dev.vineel.offers.domain.OfferValidator;
import dev.vineel.offers.domain.OfferVersion;
import dev.vineel.offers.domain.OutboxEvent;
import dev.vineel.offers.domain.OutboxStatus;
import dev.vineel.offers.domain.ProductCatalog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OfferServiceTest {

    private static final String MAKER = "alice.analyst";
    private static final String CHECKER = "bob.approver";

    private InMemoryOfferRepository offers;
    private InMemoryOutboxRepository outbox;
    private OfferService service;

    @BeforeEach
    void setUp() {
        offers = new InMemoryOfferRepository();
        outbox = new InMemoryOutboxRepository();
        TransactionRunner direct = new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        Clock clock = Clock.fixed(Instant.parse("2026-03-01T09:00:00Z"), ZoneOffset.UTC);
        service = new OfferService(offers, outbox, direct, clock,
                new OfferValidator(ProductCatalog.defaultCatalog()), 3);
    }

    private UUID approvedOffer() {
        UUID id = service.create(Fixtures.draft(), MAKER).offer().id();
        service.submit(id, MAKER);
        service.approve(id, CHECKER);
        return id;
    }

    private OutboxEvent publishedEvent() {
        UUID id = approvedOffer();
        return service.publish(id, "\"1\"", MAKER, "req-1").event();
    }

    // ---- authoring ------------------------------------------------------

    @Test
    void createStoresVersionOneAsDraft() {
        OfferDetails created = service.create(Fixtures.draft(), MAKER);
        assertEquals(OfferStatus.DRAFT, created.offer().status());
        assertEquals(1, created.version().version());
        assertEquals(MAKER, created.version().editedBy());
        assertEquals(ContentHasher.sha256Hex(Fixtures.draft()), created.version().contentHash());
        assertNull(created.approval());
    }

    @Test
    void createRejectsInvalidOffers() {
        OfferDraft invalid = Fixtures.withDates(Fixtures.draft(), Fixtures.APRIL_30, Fixtures.APRIL_1);
        ValidationException e = assertThrows(ValidationException.class, () -> service.create(invalid, MAKER));
        assertEquals("endDate", e.violations().get(0).field());
        assertTrue(offers.offers.isEmpty());
    }

    @Test
    void createRejectsOverlappingOffersForTheSameProduct() {
        service.create(Fixtures.draft(), MAKER);
        OfferDraft overlapping = Fixtures.draft("Late April", "CC-CASHBACK", "2.99",
                LocalDate.of(2026, 4, 20), LocalDate.of(2026, 5, 10));
        ValidationException e = assertThrows(ValidationException.class, () -> service.create(overlapping, MAKER));
        assertEquals("startDate", e.violations().get(0).field());
        assertTrue(e.violations().get(0).message().contains("Spring Cashback"));

        OfferDraft otherProduct = Fixtures.draft("Travel April", "CC-TRAVEL", "2.99",
                LocalDate.of(2026, 4, 20), LocalDate.of(2026, 5, 10));
        assertNotNull(service.create(otherProduct, MAKER));
    }

    @Test
    void requiresAUser() {
        ValidationException e = assertThrows(ValidationException.class, () -> service.create(Fixtures.draft(), " "));
        assertEquals("X-User", e.violations().get(0).field());
    }

    @Test
    void editCreatesANewVersionAndVoidsTheApproval() {
        UUID id = approvedOffer();
        OfferDraft edited = Fixtures.withIntroRate(Fixtures.draft(), "4.99");

        OfferDetails details = service.update(id, edited, MAKER, "\"1\"");

        assertEquals(OfferStatus.DRAFT, details.offer().status());
        assertEquals(2, details.offer().currentVersion());
        assertNull(details.approval());
        assertNull(service.get(id).approval());
        assertEquals(Fixtures.draft().content().terms(),
                offers.findVersion(id, 1).orElseThrow().draft().content().terms());
    }

    @Test
    void savingIdenticalContentKeepsTheVersionAndApproval() {
        UUID id = approvedOffer();
        OfferDetails details = service.update(id, Fixtures.withIntroRate(Fixtures.draft(), "1.990"), MAKER, null);
        assertEquals(OfferStatus.APPROVED, details.offer().status());
        assertEquals(1, details.offer().currentVersion());
        assertNotNull(details.approval());
    }

    @Test
    void editWithAStaleVersionFailsThePrecondition() {
        UUID id = service.create(Fixtures.draft(), MAKER).offer().id();
        service.update(id, Fixtures.withIntroRate(Fixtures.draft(), "4.99"), MAKER, null);
        assertThrows(PreconditionFailedException.class,
                () -> service.update(id, Fixtures.withIntroRate(Fixtures.draft(), "5.99"), MAKER, "\"1\""));
    }

    @Test
    void editIsRefusedWhilePublishing() {
        OutboxEvent event = publishedEvent();
        assertThrows(InvalidTransitionException.class,
                () -> service.update(event.offerId(), Fixtures.withIntroRate(Fixtures.draft(), "4.99"), MAKER, null));
    }

    @Test
    void editingDoesNotConflictWithItsOwnDates() {
        UUID id = service.create(Fixtures.draft(), MAKER).offer().id();
        OfferDetails details = service.update(id, Fixtures.withIntroRate(Fixtures.draft(), "0.99"), MAKER, null);
        assertEquals(2, details.offer().currentVersion());
    }

    // ---- approval -------------------------------------------------------

    @Test
    void approvalIsBoundToTheVersionAndItsHash() {
        UUID id = approvedOffer();
        OfferDetails details = service.get(id);
        assertEquals(OfferStatus.APPROVED, details.offer().status());
        assertEquals(1, details.approval().version());
        assertEquals(details.version().contentHash(), details.approval().contentHash());
        assertEquals(CHECKER, details.approval().approvedBy());
    }

    @Test
    void makerCannotApproveTheirOwnChange() {
        UUID id = service.create(Fixtures.draft(), MAKER).offer().id();
        service.submit(id, MAKER);
        assertThrows(MakerCheckerViolationException.class, () -> service.approve(id, "Alice.Analyst"));
        assertEquals(OfferStatus.PENDING_APPROVAL, service.get(id).offer().status());
    }

    @Test
    void theLastEditorIsTheMaker() {
        UUID id = service.create(Fixtures.draft(), MAKER).offer().id();
        service.update(id, Fixtures.withIntroRate(Fixtures.draft(), "4.99"), CHECKER, null);
        service.submit(id, CHECKER);
        assertThrows(MakerCheckerViolationException.class, () -> service.approve(id, CHECKER));
        assertEquals(OfferStatus.APPROVED, service.approve(id, MAKER).offer().status());
    }

    @Test
    void approvingADraftIsAnInvalidTransition() {
        UUID id = service.create(Fixtures.draft(), MAKER).offer().id();
        assertThrows(InvalidTransitionException.class, () -> service.approve(id, CHECKER));
    }

    @Test
    void unknownOfferIsNotFound() {
        assertThrows(NotFoundException.class, () -> service.get(UUID.randomUUID()));
    }

    // ---- publish --------------------------------------------------------

    @Test
    void publishMovesToPublishingAndWritesOneOutboxEvent() {
        UUID id = approvedOffer();
        PublishResult result = service.publish(id, "\"1\"", MAKER, "req-42");

        assertEquals(OfferStatus.PUBLISHING, result.offer().status());
        assertEquals(OfferStatus.PUBLISHING, service.get(id).offer().status());
        assertEquals(1, outbox.events.size());
        OutboxEvent event = result.event();
        assertEquals(OfferService.EVENT_OFFER_PUBLISHED, event.eventType());
        assertEquals(id + ":1", event.idempotencyKey());
        assertEquals(OutboxStatus.PENDING, event.status());
        assertEquals("req-42", event.requestId());
        String hash = service.get(id).approval().contentHash();
        assertTrue(event.payload().contains("\"contentHash\":\"" + hash + "\""), event.payload());
        assertTrue(event.payload().contains("\"offerId\":\"" + id + "\""));
        assertTrue(event.payload().contains("\"segmentCode\":\"MASS_RETAIL\""));
        assertTrue(event.payload().contains("\"approvedBy\":\"" + CHECKER + "\""));
    }

    @Test
    void publishRequiresIfMatch() {
        UUID id = approvedOffer();
        assertThrows(PreconditionFailedException.class, () -> service.publish(id, null, MAKER, null));
        assertThrows(PreconditionFailedException.class, () -> service.publish(id, "\"2\"", MAKER, null));
        assertThrows(PreconditionFailedException.class, () -> service.publish(id, "*", MAKER, null));
        assertTrue(outbox.events.isEmpty());
    }

    @Test
    void publishRequiresApproval() {
        UUID id = service.create(Fixtures.draft(), MAKER).offer().id();
        ConflictException e = assertThrows(ConflictException.class, () -> service.publish(id, "\"1\"", MAKER, null));
        assertEquals("not_approved", e.code());
    }

    @Test
    void publishAfterAnEditNeedsANewApproval() {
        UUID id = approvedOffer();
        service.update(id, Fixtures.withIntroRate(Fixtures.draft(), "4.99"), MAKER, null);
        assertThrows(PreconditionFailedException.class, () -> service.publish(id, "\"1\"", MAKER, null));
        ConflictException e = assertThrows(ConflictException.class, () -> service.publish(id, "\"2\"", MAKER, null));
        assertEquals("not_approved", e.code());
    }

    @Test
    void publishRefusesContentThatNoLongerMatchesTheApprovedHash() {
        UUID id = approvedOffer();
        OfferVersion stored = offers.findVersion(id, 1).orElseThrow();
        OfferContent c = stored.draft().content();
        java.util.Map<String, Object> terms = new java.util.HashMap<>(c.terms());
        terms.put("introRate", ((BigDecimal) terms.get("introRate")).add(BigDecimal.ONE));
        OfferContent tampered = new OfferContent(c.name(), c.productCode(), c.startDate(), c.endDate(), c.budgetCap(),
                terms, c.disclaimer(), c.messages(), c.eligibility());
        offers.versions.put(id + ":1", new OfferVersion(id, 1, new OfferDraft(tampered, stored.draft().audience()),
                stored.contentHash(), stored.editedBy(), stored.createdAt()));

        ConflictException e = assertThrows(ConflictException.class, () -> service.publish(id, "\"1\"", MAKER, null));
        assertEquals("approval_hash_mismatch", e.code());
        assertEquals(OfferStatus.APPROVED, service.get(id).offer().status());
        assertTrue(outbox.events.isEmpty());
    }

    @Test
    void publishingTwiceIsRefused() {
        UUID id = approvedOffer();
        service.publish(id, "\"1\"", MAKER, null);
        assertThrows(ConflictException.class, () -> service.publish(id, "\"1\"", MAKER, null));
        assertEquals(1, outbox.events.size());
    }

    // ---- outbox relay ---------------------------------------------------

    @Test
    void ackMarksTheEventSentAndTheOfferLive() {
        OutboxEvent event = publishedEvent();
        OutboxEvent acked = service.acknowledge(event.eventId());
        assertEquals(OutboxStatus.SENT, acked.status());
        OfferDetails details = service.get(event.offerId());
        assertEquals(OfferStatus.LIVE, details.offer().status());
        assertEquals(Integer.valueOf(1), details.offer().liveVersion());
        assertTrue(service.pendingEvents(10).isEmpty());
    }

    @Test
    void ackIsIdempotent() {
        OutboxEvent event = publishedEvent();
        service.acknowledge(event.eventId());
        OutboxEvent second = service.acknowledge(event.eventId());
        assertEquals(OutboxStatus.SENT, second.status());
        assertEquals(OfferStatus.LIVE, service.get(event.offerId()).offer().status());
    }

    @Test
    void failureBelowTheLimitKeepsTheEventPending() {
        OutboxEvent event = publishedEvent();
        OutboxEvent failed = service.recordFailure(event.eventId(), "503 from Marketing Cloud", 2, false);
        assertEquals(OutboxStatus.PENDING, failed.status());
        assertEquals(2, failed.attempts());
        assertEquals("503 from Marketing Cloud", failed.lastError());
        assertEquals(OfferStatus.PUBLISHING, service.get(event.offerId()).offer().status());

        // Reports never lower the attempt count.
        assertEquals(2, service.recordFailure(event.eventId(), "late report", 1, false).attempts());
    }

    @Test
    void failureAtTheLimitDeadLettersAndMarksSyncFailed() {
        OutboxEvent event = publishedEvent();
        OutboxEvent dead = service.recordFailure(event.eventId(), "still 503", 3, false);
        assertEquals(OutboxStatus.DEAD_LETTERED, dead.status());
        assertEquals(OfferStatus.SYNC_FAILED, service.get(event.offerId()).offer().status());

        OutboxEvent repeated = service.recordFailure(event.eventId(), "still 503", 3, false);
        assertEquals(OutboxStatus.DEAD_LETTERED, repeated.status());
        assertEquals(3, repeated.attempts());

        ConflictException e = assertThrows(ConflictException.class, () -> service.acknowledge(event.eventId()));
        assertEquals("event_dead_lettered", e.code());
    }

    @Test
    void permanentFailureDeadLettersImmediately() {
        OutboxEvent event = publishedEvent();
        OutboxEvent dead = service.recordFailure(event.eventId(), "400 bad row", 1, true);
        assertEquals(OutboxStatus.DEAD_LETTERED, dead.status());
        assertEquals(OfferStatus.SYNC_FAILED, service.get(event.offerId()).offer().status());
    }

    @Test
    void failureReportAfterAckChangesNothing() {
        OutboxEvent event = publishedEvent();
        service.acknowledge(event.eventId());
        assertEquals(OutboxStatus.SENT, service.recordFailure(event.eventId(), "late", 5, false).status());
        assertEquals(OfferStatus.LIVE, service.get(event.offerId()).offer().status());
    }

    @Test
    void longFailureReasonsAreTruncated() {
        OutboxEvent event = publishedEvent();
        String reason = "x".repeat(OfferService.MAX_ERROR_LENGTH + 50);
        assertEquals(OfferService.MAX_ERROR_LENGTH,
                service.recordFailure(event.eventId(), reason, 1, false).lastError().length());
    }

    @Test
    void unknownEventIsNotFound() {
        assertThrows(NotFoundException.class, () -> service.acknowledge(UUID.randomUUID()));
        assertThrows(NotFoundException.class, () -> service.recordFailure(UUID.randomUUID(), "x", 1, false));
    }

    @Test
    void pendingEventsAreOldestFirstAndLimited() {
        UUID first = approvedOffer();
        service.publish(first, "\"1\"", MAKER, null);
        UUID second = service.create(Fixtures.draft("Travel", "CC-TRAVEL", "4.99", Fixtures.APRIL_1, Fixtures.APRIL_30), MAKER)
                .offer().id();
        service.submit(second, MAKER);
        service.approve(second, CHECKER);
        service.publish(second, "\"1\"", MAKER, null);

        List<OutboxEvent> pending = service.pendingEvents(10);
        assertEquals(List.of(first, second), pending.stream().map(OutboxEvent::offerId).toList());
        assertEquals(1, service.pendingEvents(1).size());
        assertEquals(1, service.pendingEvents(0).size());
    }

    @Test
    void editingALiveOfferStartsANewReviewCycle() {
        OutboxEvent event = publishedEvent();
        service.acknowledge(event.eventId());
        OfferDetails edited = service.update(event.offerId(), Fixtures.withIntroRate(Fixtures.draft(), "2.99"), MAKER, "\"1\"");
        assertEquals(OfferStatus.DRAFT, edited.offer().status());
        assertEquals(2, edited.offer().currentVersion());
        assertEquals(Integer.valueOf(1), edited.offer().liveVersion());
        assertNotEquals(event.idempotencyKey(), OutboxEvent.idempotencyKey(event.offerId(), 2));
    }
}
