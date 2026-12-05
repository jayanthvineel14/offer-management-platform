package dev.vineel.offers.domain.decisioning;

import dev.vineel.offers.Fixtures;
import dev.vineel.offers.domain.Approval;
import dev.vineel.offers.domain.ContentHasher;
import dev.vineel.offers.domain.Offer;
import dev.vineel.offers.domain.OfferStatus;
import dev.vineel.offers.domain.OfferVersion;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuardrailEvaluatorTest {

    private static final OffsetDateTime T0 = OffsetDateTime.parse("2026-03-01T09:00:00Z");
    private static final LocalDate SEND = LocalDate.of(2026, 4, 1);
    private static final GuardrailEvaluator.Settings SETTINGS =
            new GuardrailEvaluator.Settings(new BigDecimal("20"), 300_000, List.of("seed-qa"));

    private final UUID id = UUID.randomUUID();
    private final OfferVersion version = new OfferVersion(id, 2, Fixtures.draft(), ContentHasher.sha256Hex(Fixtures.draft()),
            "alice", T0);
    private final RunOffer bound = new RunOffer(UUID.randomUUID(), id, 2, version.contentHash());
    private final Approval approval = new Approval(id, 2, version.contentHash(), "bob", T0);

    private GuardrailEvaluator.OfferState state(Offer offer) {
        return new GuardrailEvaluator.OfferState(bound, offer, version, approval);
    }

    private Offer offer(OfferStatus status, int current, Integer live) {
        return new Offer(id, status, current, live, "alice", T0, T0);
    }

    private static RunAudience audience(long rows, Long previous) {
        return new RunAudience(UUID.randomUUID(), UUID.randomUUID(), "EMAIL", "f.csv", "a".repeat(64), rows, previous,
                AudienceStatus.PENDING, null, null, null, null, T0);
    }

    @Test
    void aLiveOfferOnItsBoundVersionPasses() {
        GuardrailResult r = GuardrailEvaluator.offerUnchanged(state(offer(OfferStatus.LIVE, 2, 2)));
        assertEquals(GuardrailOutcome.PASS, r.outcome());
        assertTrue(r.detail().startsWith("\"Spring Cashback\": version 2 is approved and live, hash "));
    }

    @Test
    void anyChangeToTheBoundOfferFails() {
        assertTrue(GuardrailEvaluator.offerUnchanged(state(offer(OfferStatus.DRAFT, 3, 2))).detail()
                .contains("bound to version 2 but the offer is now at version 3 (DRAFT)"));
        assertTrue(GuardrailEvaluator.offerUnchanged(state(offer(OfferStatus.SYNC_FAILED, 2, 1))).detail()
                .contains("is SYNC_FAILED; version 2 must be live"));
        GuardrailEvaluator.OfferState otherApproval = new GuardrailEvaluator.OfferState(bound, offer(OfferStatus.LIVE, 2, 2),
                version, new Approval(id, 2, "f".repeat(64), "bob", T0));
        assertTrue(GuardrailEvaluator.offerUnchanged(otherApproval).detail().contains("does not match the content hash"));
        OfferVersion tampered = new OfferVersion(id, 2, Fixtures.withIntroRate(Fixtures.draft(), "9"), version.contentHash(),
                "alice", T0);
        GuardrailEvaluator.OfferState edited = new GuardrailEvaluator.OfferState(bound, offer(OfferStatus.LIVE, 2, 2),
                tampered, approval);
        assertTrue(GuardrailEvaluator.offerUnchanged(edited).detail().contains("no longer matches its approved hash"));
        GuardrailEvaluator.OfferState gone = new GuardrailEvaluator.OfferState(bound, null, null, null);
        assertEquals(GuardrailOutcome.FAIL, GuardrailEvaluator.offerUnchanged(gone).outcome());
    }

    @Test
    void theSendDateMustBeInsideTheOfferWindowAndNotPast() {
        assertEquals(GuardrailOutcome.PASS, GuardrailEvaluator.activeWindow(state(null), LocalDate.of(2026, 4, 30)).outcome());
        assertEquals("\"Spring Cashback\" runs 2026-04-01 to 2026-04-30, not on the send date 2026-05-01",
                GuardrailEvaluator.activeWindow(state(null), LocalDate.of(2026, 5, 1)).detail());
        List<GuardrailResult> late = GuardrailEvaluator.deliveryReadiness(List.of(), SEND, SEND.plusDays(1), SETTINGS);
        assertEquals(GuardrailOutcome.FAIL, late.get(0).outcome());
        List<GuardrailResult> noSeeds = GuardrailEvaluator.deliveryReadiness(List.of(), SEND, SEND,
                new GuardrailEvaluator.Settings(BigDecimal.TEN, 10, List.of()));
        assertEquals(GuardrailOutcome.FAIL, noSeeds.get(1).outcome());
        assertEquals(GuardrailResult.SEED_LIST, noSeeds.get(1).code());
    }

    @Test
    void driftIsMeasuredAgainstTheLastDelivery() {
        BigDecimal threshold = new BigDecimal("20");
        assertEquals(GuardrailOutcome.PASS, GuardrailEvaluator.drift(audience(500, null), threshold).outcome());
        assertEquals(GuardrailOutcome.PASS, GuardrailEvaluator.drift(audience(1_200, 1_000L), threshold).outcome());
        GuardrailResult grew = GuardrailEvaluator.drift(audience(1_201, 1_000L), threshold);
        assertEquals(GuardrailOutcome.NEEDS_SECOND_APPROVAL, grew.outcome());
        assertEquals("1201 customers against 1000 last time (+20.1%, threshold 20%)", grew.detail());
        assertEquals("700 customers against 1000 last time (-30.0%, threshold 20%)",
                GuardrailEvaluator.drift(audience(700, 1_000L), threshold).detail());
        assertEquals(GuardrailOutcome.NEEDS_SECOND_APPROVAL, GuardrailEvaluator.drift(audience(1, 0L), threshold).outcome());
        assertEquals(GuardrailOutcome.PASS, GuardrailEvaluator.drift(audience(0, 0L), threshold).outcome());
    }

    @Test
    void audienceSizeIsLimitedByTheOfferCapAndThePlatformCeiling() {
        RunResult result = new RunResult("r", "h", List.of(new RunResult.OfferResult(id, 2, version.contentHash(), 250_001)),
                List.of(), 0);
        GuardrailEvaluator.Evaluation overOfferCap = GuardrailEvaluator.evaluate(List.of(state(offer(OfferStatus.LIVE, 2, 2))),
                SEND, SEND, result, List.of(audience(250_001, 250_000L)), SETTINGS);
        assertTrue(overOfferCap.blocked());
        assertFalse(overOfferCap.driftBreached());

        GuardrailEvaluator.Evaluation overCeiling = GuardrailEvaluator.evaluate(List.of(state(offer(OfferStatus.LIVE, 2, 2))),
                SEND, SEND, result, List.of(), new GuardrailEvaluator.Settings(new BigDecimal("20"), 1_000, List.of("s")));
        GuardrailResult max = overCeiling.results().stream()
                .filter(r -> r.code().equals(GuardrailResult.MAX_AUDIENCE)).findFirst().orElseThrow();
        assertEquals("\"Spring Cashback\": 250001 customers exceeds the limit of 1000", max.detail());
    }
}
