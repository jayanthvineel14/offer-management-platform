package dev.vineel.offers.application.decisioning;

import dev.vineel.offers.Fixtures;
import dev.vineel.offers.MutableClock;
import dev.vineel.offers.application.ConflictException;
import dev.vineel.offers.application.InMemoryOfferRepository;
import dev.vineel.offers.application.InMemoryOutboxRepository;
import dev.vineel.offers.application.MakerCheckerViolationException;
import dev.vineel.offers.application.OfferService;
import dev.vineel.offers.application.TransactionRunner;
import dev.vineel.offers.application.ValidationException;
import dev.vineel.offers.domain.OfferDraft;
import dev.vineel.offers.domain.OfferValidator;
import dev.vineel.offers.domain.OutboxEvent;
import dev.vineel.offers.domain.OutboxStatus;
import dev.vineel.offers.domain.ProductCatalog;
import dev.vineel.offers.domain.Violation;
import dev.vineel.offers.domain.decisioning.AudienceStatus;
import dev.vineel.offers.domain.decisioning.ContactPolicy;
import dev.vineel.offers.domain.decisioning.DecisionRun;
import dev.vineel.offers.domain.decisioning.DecisionRunStatus;
import dev.vineel.offers.domain.decisioning.GuardrailEvaluator;
import dev.vineel.offers.domain.decisioning.GuardrailOutcome;
import dev.vineel.offers.domain.decisioning.GuardrailResult;
import dev.vineel.offers.domain.decisioning.ResponseEvent;
import dev.vineel.offers.domain.decisioning.ResponseType;
import dev.vineel.offers.domain.decisioning.RunAudience;
import dev.vineel.offers.domain.decisioning.RunOffer;
import dev.vineel.offers.domain.decisioning.RunResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DecisionRunServiceTest {

    static final String MAKER = "alice.analyst";
    static final String CHECKER = "bob.approver";
    static final String THIRD = "carol.compliance";
    static final LocalDate SEND = LocalDate.of(2026, 4, 1);

    private InMemoryOfferRepository offers;
    private InMemoryOutboxRepository outbox;
    private InMemoryDecisionRunRepository runs;
    private InMemoryResponseRepository responses;
    private MutableClock clock;
    private OfferService offerService;
    private DecisionRunService service;

    @BeforeEach
    void setUp() {
        offers = new InMemoryOfferRepository();
        outbox = new InMemoryOutboxRepository();
        runs = new InMemoryDecisionRunRepository();
        responses = new InMemoryResponseRepository();
        clock = new MutableClock(Instant.parse("2026-03-20T09:00:00Z"));
        TransactionRunner direct = new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        offerService = new OfferService(offers, outbox, direct, clock,
                new OfferValidator(ProductCatalog.defaultCatalog()), 3);
        DecisioningSettings settings = new DecisioningSettings(
                new GuardrailEvaluator.Settings(new BigDecimal("20"), 1_000_000, List.of("seed-qa", "seed-compliance")),
                ContactPolicy.defaults(), Duration.ofMinutes(30));
        service = new DecisionRunService(runs, offers, outbox, responses, direct, clock,
                ProductCatalog.defaultCatalog(), settings, 3);
    }

    /** Takes an offer through creation, approval and publishing until it is LIVE. */
    private UUID liveOffer(OfferDraft draft) {
        UUID id = offerService.create(draft, MAKER).offer().id();
        offerService.submit(id, MAKER);
        offerService.approve(id, CHECKER);
        OutboxEvent published = offerService.publish(id, "\"1\"", MAKER, null).event();
        offerService.acknowledge(published.eventId());
        return id;
    }

    private UUID liveOffer() {
        return liveOffer(Fixtures.draft());
    }

    /** A result the engine could have produced for the run, with the given rows per channel. */
    private RunResult result(UUID runId, long emailRows, long smsRows) {
        DecisionRun run = runs.find(runId).orElseThrow();
        List<RunResult.OfferResult> offerResults = new ArrayList<>();
        List<RunResult.AudienceFile> files = new ArrayList<>();
        for (RunOffer o : runs.findOffers(runId)) {
            offerResults.add(new RunResult.OfferResult(o.offerId(), o.version(), o.contentHash(), Math.max(emailRows, smsRows)));
            files.add(file(o.offerId(), "EMAIL", emailRows));
            files.add(file(o.offerId(), "SMS", smsRows));
        }
        return new RunResult(runId.toString(), run.manifestSha256(), offerResults, files, 10);
    }

    private static RunResult.AudienceFile file(UUID offerId, String channel, long rows) {
        return new RunResult.AudienceFile(offerId, channel, "audience-" + offerId + "-" + channel + ".csv", rows, "ab".repeat(32));
    }

    private UUID decidedRun(UUID offerId, long emailRows, long smsRows) {
        UUID runId = service.request(List.of(offerId), SEND, null, MAKER).run().id();
        service.claim().orElseThrow();
        service.complete(runId, result(runId, emailRows, smsRows), "{}");
        return runId;
    }

    private List<OutboxEvent> deliveryEvents() {
        return outbox.events.values().stream()
                .filter(e -> e.eventType().equals(DecisionRunService.EVENT_AUDIENCE_DELIVERY))
                .toList();
    }

    private DecisionRun run(UUID id) {
        return runs.find(id).orElseThrow();
    }

    private static GuardrailResult guardrail(DecisionRun run, String code, String channel) {
        return run.guardrails().stream()
                .filter(g -> g.code().equals(code) && java.util.Objects.equals(g.channel(), channel))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void aRunIsBoundToEachOffersApprovedVersionAndHash() {
        UUID offerId = liveOffer();
        DecisionRunDetails details = service.request(List.of(offerId), SEND, null, MAKER);
        DecisionRun run = details.run();
        assertEquals(DecisionRunStatus.REQUESTED, run.status());
        assertEquals("campaign-2026-04", run.campaignSalt());
        RunOffer bound = runs.findOffers(run.id()).get(0);
        assertEquals(1, bound.version());
        assertEquals(offers.findVersion(offerId, 1).orElseThrow().contentHash(), bound.contentHash());
        assertTrue(run.manifestJson().contains("\"contentHash\":\"" + bound.contentHash() + "\""));
        assertEquals(DecisionRunService.sha256(run.manifestJson()), run.manifestSha256());
        assertEquals("Spring Cashback", details.offers().get(0).name());
    }

    @Test
    void onlyLiveOffersActiveOnTheSendDateCanBeDecided() {
        UUID draftOnly = offerService.create(Fixtures.draft("Draft", "CC-TRAVEL", "1", Fixtures.APRIL_1, Fixtures.APRIL_30),
                MAKER).offer().id();
        UUID live = liveOffer();
        ValidationException e = assertThrows(ValidationException.class,
                () -> service.request(List.of(draftOnly, live, live), LocalDate.of(2026, 5, 2), "Spring!", MAKER));
        assertEquals(List.of("campaignSalt: use 3-64 lower-case letters, digits and -"),
                e.violations().stream().map(v -> v.field() + ": " + v.message()).toList());

        e = assertThrows(ValidationException.class,
                () -> service.request(List.of(draftOnly, live, live), LocalDate.of(2026, 5, 2), "spring", MAKER));
        assertEquals(List.of(
                "offerIds[0]: \"Draft\" is DRAFT; only live offers can be decided",
                "offerIds[1]: \"Spring Cashback\" runs 2026-04-01 to 2026-04-30, not on 2026-05-02",
                "offerIds[2]: duplicates an earlier offer"),
                e.violations().stream().map(v -> v.field() + ": " + v.message()).toList());

        e = assertThrows(ValidationException.class, () -> service.request(List.of(), LocalDate.of(2026, 3, 19), null, MAKER));
        assertEquals(List.of("offerIds", "sendDate"), e.violations().stream().map(Violation::field).toList());
        assertTrue(runs.runs.isEmpty());
    }

    @Test
    void eachRunIsClaimedOnceUntilItsLeaseExpires() {
        UUID runId = service.request(List.of(liveOffer()), SEND, "spring", MAKER).run().id();
        DecisionRun claimed = service.claim().orElseThrow();
        assertEquals(runId, claimed.id());
        assertEquals(DecisionRunStatus.RUNNING, run(runId).status());
        assertTrue(service.claim().isEmpty());

        clock.advance(Duration.ofMinutes(31));
        assertEquals(runId, service.claim().orElseThrow().id(), "an engine that stopped answering loses its claim");
        assertTrue(service.claim().isEmpty());
    }

    @Test
    void aResultIsCheckedAgainstGuardrailsAndAwaitsApproval() {
        UUID runId = decidedRun(liveOffer(), 1_200, 800);
        DecisionRun run = run(runId);
        assertEquals(DecisionRunStatus.AWAITING_APPROVAL, run.status());
        assertFalse(run.driftBreached());
        assertEquals("{}", run.summaryJson());
        assertEquals(GuardrailOutcome.PASS, guardrail(run, GuardrailResult.OFFER_UNCHANGED, null).outcome());
        assertEquals(GuardrailOutcome.PASS, guardrail(run, GuardrailResult.MAX_AUDIENCE, null).outcome());
        assertEquals("1200 customers; first delivery, no baseline",
                guardrail(run, GuardrailResult.AUDIENCE_DRIFT, "EMAIL").detail());
        assertEquals("2 seed contact(s) are added to every audience", guardrail(run, GuardrailResult.SEED_LIST, null).detail());
        assertEquals(List.of(AudienceStatus.PENDING, AudienceStatus.PENDING),
                runs.findAudiences(runId).stream().map(RunAudience::status).toList());
    }

    @Test
    void resultsForAnotherManifestOrOtherOffersAreRefused() {
        UUID offerId = liveOffer();
        UUID runId = service.request(List.of(offerId), SEND, null, MAKER).run().id();
        service.claim();
        RunResult good = result(runId, 10, 10);

        RunResult otherManifest = new RunResult(good.runId(), "0".repeat(64), good.offers(), good.files(), 0);
        assertEquals("manifest_mismatch",
                assertThrows(ConflictException.class, () -> service.complete(runId, otherManifest, "{}")).code());

        RunResult missingFile = new RunResult(good.runId(), good.manifestSha256(), good.offers(), good.files().subList(0, 1), 0);
        assertEquals("result_mismatch",
                assertThrows(ConflictException.class, () -> service.complete(runId, missingFile, "{}")).code());

        RunResult otherVersion = new RunResult(good.runId(), good.manifestSha256(),
                List.of(new RunResult.OfferResult(offerId, 2, good.offers().get(0).contentHash(), 10)), good.files(), 0);
        assertEquals("result_mismatch",
                assertThrows(ConflictException.class, () -> service.complete(runId, otherVersion, "{}")).code());

        assertEquals(DecisionRunStatus.RUNNING, run(runId).status());
        assertTrue(runs.audiences.isEmpty());
    }

    @Test
    void anAudienceAboveTheOffersCapBlocksTheRun() {
        UUID runId = decidedRun(liveOffer(), 250_001, 10);
        DecisionRun run = run(runId);
        assertEquals(DecisionRunStatus.BLOCKED, run.status());
        assertEquals("\"Spring Cashback\": 250001 customers exceeds the limit of 250000",
                guardrail(run, GuardrailResult.MAX_AUDIENCE, null).detail());
        assertEquals("run_not_awaiting_approval",
                assertThrows(ConflictException.class, () -> service.approveDelivery(runId, CHECKER)).code());
        assertEquals(DecisionRunStatus.CANCELLED, service.cancel(runId, MAKER).run().status());
    }

    @Test
    void approvalQueuesOneDeliveryEventPerNonEmptyAudience() {
        UUID offerId = liveOffer();
        UUID runId = decidedRun(offerId, 1_000, 0);
        DecisionRunDetails approved = service.approveDelivery(runId, MAKER);
        assertEquals(DecisionRunStatus.DELIVERING, approved.run().status());
        assertEquals(MAKER, approved.run().approvedBy(), "without drift the requester may release the run");

        List<OutboxEvent> events = deliveryEvents();
        assertEquals(1, events.size());
        OutboxEvent event = events.get(0);
        assertEquals(runId + ":" + offerId + ":EMAIL", event.idempotencyKey());
        assertTrue(event.payload().contains("\"expectedRows\":1002"));
        assertTrue(event.payload().contains("\"seedKeys\":[\"seed-qa\",\"seed-compliance\"]"));
        assertTrue(event.payload().contains("\"file\":\"" + runId + "/audience-" + offerId + "-EMAIL.csv\""));
        List<RunAudience> audiences = runs.findAudiences(runId);
        assertEquals(AudienceStatus.QUEUED, audiences.get(0).status());
        assertEquals(event.eventId(), audiences.get(0).eventId());
        assertEquals(AudienceStatus.SKIPPED, audiences.get(1).status());
    }

    @Test
    void driftBeyondTheThresholdNeedsSomeoneOtherThanTheRequester() {
        UUID offerId = liveOffer();
        UUID first = decidedRun(offerId, 1_000, 500);
        service.approveDelivery(first, MAKER);
        for (OutboxEvent e : deliveryEvents()) {
            service.acknowledgeDelivery(e.eventId(), null);
        }
        assertEquals(DecisionRunStatus.DELIVERED, run(first).status());

        UUID second = decidedRun(offerId, 1_300, 520);
        DecisionRun run = run(second);
        assertTrue(run.driftBreached());
        GuardrailResult email = guardrail(run, GuardrailResult.AUDIENCE_DRIFT, "EMAIL");
        assertEquals(GuardrailOutcome.NEEDS_SECOND_APPROVAL, email.outcome());
        assertEquals("1300 customers against 1000 last time (+30.0%, threshold 20%)", email.detail());
        assertEquals(GuardrailOutcome.PASS, guardrail(run, GuardrailResult.AUDIENCE_DRIFT, "SMS").outcome());

        assertThrows(MakerCheckerViolationException.class, () -> service.approveDelivery(second, MAKER));
        assertEquals(DecisionRunStatus.AWAITING_APPROVAL, run(second).status());
        assertEquals(DecisionRunStatus.DELIVERING, service.approveDelivery(second, THIRD).run().status());
    }

    @Test
    void anOfferEditedAfterTheRunIsRejectedAtApproval() {
        UUID offerId = liveOffer();
        UUID runId = decidedRun(offerId, 100, 100);
        offerService.update(offerId, Fixtures.withIntroRate(Fixtures.draft(), "2.49"), MAKER, null);

        ConflictException e = assertThrows(ConflictException.class, () -> service.approveDelivery(runId, CHECKER));
        assertEquals("guardrail_failed", e.code());
        DecisionRun run = run(runId);
        assertEquals(DecisionRunStatus.REJECTED, run.status());
        assertTrue(run.failureReason().contains("\"Spring Cashback\" was edited after approval: the run is bound to"
                + " version 1 but the offer is now at version 2 (DRAFT)"), run.failureReason());
        assertTrue(deliveryEvents().isEmpty());
    }

    @Test
    void aRunWhoseSendDatePassedIsRejectedAtApproval() {
        UUID runId = decidedRun(liveOffer(), 100, 100);
        clock.advance(Duration.ofDays(13));
        assertEquals("guardrail_failed",
                assertThrows(ConflictException.class, () -> service.approveDelivery(runId, CHECKER)).code());
        assertTrue(run(runId).failureReason().contains("Send date 2026-04-01 has passed"));
    }

    @Test
    void theRunIsDeliveredWhenEveryAudienceIs() {
        UUID runId = decidedRun(liveOffer(), 1_000, 600);
        service.approveDelivery(runId, CHECKER);
        List<OutboxEvent> events = deliveryEvents();
        service.acknowledgeDelivery(events.get(0).eventId(), 1_002L);
        assertEquals(DecisionRunStatus.DELIVERING, run(runId).status());
        service.acknowledgeDelivery(events.get(1).eventId(), 602L);
        assertEquals(DecisionRunStatus.DELIVERED, run(runId).status());
        assertEquals(List.of(1_002L, 602L), runs.findAudiences(runId).stream().map(RunAudience::acceptedRows).toList());
        assertEquals(OutboxStatus.SENT, service.acknowledgeDelivery(events.get(1).eventId(), 602L).status(), "repeat ack is harmless");
    }

    @Test
    void aReconciliationMismatchFailsTheRunAndWithdrawsTheRest() {
        UUID runId = decidedRun(liveOffer(), 1_000, 600);
        service.approveDelivery(runId, CHECKER);
        List<OutboxEvent> events = deliveryEvents();

        OutboxEvent failed = service.acknowledgeDelivery(events.get(0).eventId(), 990L);
        assertEquals(OutboxStatus.DEAD_LETTERED, failed.status());
        assertEquals("Marketing Cloud holds 990 rows, expected 1002", failed.lastError());
        assertEquals(OutboxStatus.CANCELLED, outbox.find(events.get(1).eventId()).orElseThrow().status());
        List<RunAudience> audiences = runs.findAudiences(runId);
        assertEquals(List.of(AudienceStatus.FAILED, AudienceStatus.CANCELLED),
                audiences.stream().map(RunAudience::status).toList());
        DecisionRun run = run(runId);
        assertEquals(DecisionRunStatus.FAILED, run.status());
        assertTrue(run.failureReason().endsWith("on EMAIL failed: Marketing Cloud holds 990 rows, expected 1002"));
        assertTrue(offerService.pendingEvents(10).isEmpty(), "nothing of the failed run is left for the relay");
    }

    @Test
    void deliveryFailuresAreRetriedUntilTheAttemptLimit() {
        UUID runId = decidedRun(liveOffer(), 1_000, 600);
        service.approveDelivery(runId, CHECKER);
        UUID eventId = deliveryEvents().get(0).eventId();

        assertEquals(OutboxStatus.PENDING, service.recordDeliveryFailure(eventId, "503 from rowset", 2, false).status());
        assertEquals(DecisionRunStatus.DELIVERING, run(runId).status());
        OutboxEvent dead = service.recordDeliveryFailure(eventId, "503 from rowset", 3, false);
        assertEquals(OutboxStatus.DEAD_LETTERED, dead.status());
        assertEquals(DecisionRunStatus.FAILED, run(runId).status());
        assertEquals(dead, service.recordDeliveryFailure(eventId, "late report", 4, false), "reports after the end change nothing");
    }

    @Test
    void anEngineFailureEndsTheRun() {
        UUID runId = service.request(List.of(liveOffer()), SEND, null, MAKER).run().id();
        service.claim();
        assertEquals(DecisionRunStatus.FAILED, service.fail(runId, "snapshot control file is missing").status());
        assertEquals("snapshot control file is missing", run(runId).failureReason());
        assertEquals(DecisionRunStatus.FAILED, service.fail(runId, "again").status());
        assertEquals("snapshot control file is missing", run(runId).failureReason());
    }

    @Test
    void cancelledRunsCannotBeCancelledAgain() {
        UUID runId = service.request(List.of(liveOffer()), SEND, null, MAKER).run().id();
        DecisionRun cancelled = service.cancel(runId, CHECKER).run();
        assertEquals(DecisionRunStatus.CANCELLED, cancelled.status());
        assertEquals("Cancelled by " + CHECKER, cancelled.failureReason());
        assertEquals("run_not_cancellable",
                assertThrows(ConflictException.class, () -> service.cancel(runId, CHECKER)).code());
        assertTrue(service.claim().isEmpty());
    }

    @Test
    void contactHistoryCoversRecentSendsApplicationsAndWithdrawnConsent() {
        UUID offerId = liveOffer();
        UUID runId = service.request(List.of(offerId), SEND, null, MAKER).run().id();
        OffsetDateTime send = SEND.atStartOfDay().atOffset(java.time.ZoneOffset.UTC);
        String k1 = "0".repeat(31) + "1";
        String k2 = "0".repeat(31) + "2";
        responses.insert(new ResponseEvent("e1", k1, "EMAIL", ResponseType.SENT, send.minusDays(10), offerId, null, "CC-CASHBACK"), send);
        responses.insert(new ResponseEvent("e2", k1, "EMAIL", ResponseType.SENT, send.minusDays(40), offerId, null, "CC-CASHBACK"), send);
        responses.insert(new ResponseEvent("e3", k2, "SMS", ResponseType.APPLIED, send.minusDays(60), offerId, null, "CC-CASHBACK"), send);
        responses.insert(new ResponseEvent("e4", k2, "SMS", ResponseType.APPLIED, send.minusDays(100), offerId, null, "CC-CASHBACK"), send);
        responses.insert(new ResponseEvent("e5", k2, "EMAIL", ResponseType.OPENED, send.minusDays(1), offerId, null, "CC-CASHBACK"), send);
        responses.revokeConsent(k2, "SMS", send.minusDays(3), "e6");
        assertEquals("""
                customer_key,channel,event_type,event_date,product_code
                %s,EMAIL,SENT,2026-03-22,CC-CASHBACK
                %s,SMS,APPLIED,2026-01-31,CC-CASHBACK
                %s,SMS,UNSUBSCRIBED,2026-03-29,
                """.formatted(k1, k2, k2), service.contactHistory(runId));
    }

    @Test
    void detailsIncludeResponsesForTheRun() {
        UUID offerId = liveOffer();
        UUID runId = decidedRun(offerId, 10, 10);
        responses.insert(new ResponseEvent("r1", "k1", "EMAIL", ResponseType.SENT, OffsetDateTime.now(clock), offerId, runId, null),
                OffsetDateTime.now(clock));
        responses.insert(new ResponseEvent("r2", "k2", "EMAIL", ResponseType.SENT, OffsetDateTime.now(clock), offerId, runId, null),
                OffsetDateTime.now(clock));
        DecisionRunDetails details = service.get(runId);
        assertEquals(List.of(new ResponseRepository.ResponseCount(offerId, "EMAIL", ResponseType.SENT, 2)), details.responses());
        assertNull(details.run().approvedBy());
    }
}
