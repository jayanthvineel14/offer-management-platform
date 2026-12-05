package dev.vineel.offers.domain.decisioning;

import dev.vineel.offers.domain.Approval;
import dev.vineel.offers.domain.ContentHasher;
import dev.vineel.offers.domain.Offer;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferStatus;
import dev.vineel.offers.domain.OfferVersion;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Pre-delivery guardrails. Evaluated when the engine reports a result, and the
 * time-sensitive ones again when someone approves delivery, because an offer
 * can be edited or a send date can pass while a run waits for approval.
 */
public final class GuardrailEvaluator {

    /**
     * @param driftThresholdPercent audience size change against the last delivery that needs a second approver
     * @param maxAudiencePerOffer   platform-wide ceiling on customers per offer, on top of each offer's own cap
     * @param seedKeys              test contacts added to every delivery
     */
    public record Settings(BigDecimal driftThresholdPercent, long maxAudiencePerOffer, List<String> seedKeys) {

        public Settings {
            seedKeys = List.copyOf(seedKeys);
        }
    }

    /** What is known now about an offer a run is bound to. Any of the last three may be null if it no longer exists. */
    public record OfferState(RunOffer bound, Offer offer, OfferVersion boundVersion, Approval approval) {
    }

    public record Evaluation(List<GuardrailResult> results, boolean blocked, boolean driftBreached) {
    }

    private GuardrailEvaluator() {
    }

    /** Checks that must still hold at the moment delivery is approved. */
    public static List<GuardrailResult> deliveryReadiness(List<OfferState> states, LocalDate sendDate, LocalDate today,
                                                          Settings settings) {
        List<GuardrailResult> results = new ArrayList<>();
        results.add(today.isAfter(sendDate)
                ? fail(GuardrailResult.SEND_DATE, null, null, "Send date " + sendDate + " has passed")
                : pass(GuardrailResult.SEND_DATE, null, null, "Send date " + sendDate + " is not in the past"));
        for (OfferState state : states) {
            results.add(offerUnchanged(state));
            results.add(activeWindow(state, sendDate));
        }
        results.add(settings.seedKeys().isEmpty()
                ? fail(GuardrailResult.SEED_LIST, null, null, "No seed contacts are configured; every delivery must include them")
                : pass(GuardrailResult.SEED_LIST, null, null, settings.seedKeys().size()
                        + " seed contact(s) are added to every audience"));
        return results;
    }

    /** All guardrails for a fresh result: readiness, audience size limits and drift against the last delivery. */
    public static Evaluation evaluate(List<OfferState> states, LocalDate sendDate, LocalDate today, RunResult result,
                                      List<RunAudience> audiences, Settings settings) {
        List<GuardrailResult> results = new ArrayList<>(deliveryReadiness(states, sendDate, today, settings));
        Map<UUID, RunResult.OfferResult> byOffer = result.offers().stream()
                .collect(Collectors.toMap(RunResult.OfferResult::offerId, Function.identity()));
        for (OfferState state : states) {
            RunResult.OfferResult offerResult = byOffer.get(state.bound().offerId());
            long audience = offerResult == null ? 0 : offerResult.audience();
            long offerCap = state.boundVersion() == null ? 0 : state.boundVersion().draft().audience().audienceCap();
            long limit = Math.min(offerCap, settings.maxAudiencePerOffer());
            String name = name(state);
            results.add(audience <= limit
                    ? pass(GuardrailResult.MAX_AUDIENCE, state.bound().offerId(), null,
                    name + ": " + audience + " customers, limit " + limit)
                    : fail(GuardrailResult.MAX_AUDIENCE, state.bound().offerId(), null,
                    name + ": " + audience + " customers exceeds the limit of " + limit));
        }
        for (RunAudience a : audiences) {
            results.add(drift(a, settings.driftThresholdPercent()));
        }
        boolean blocked = results.stream().anyMatch(r -> r.outcome() == GuardrailOutcome.FAIL);
        boolean drift = results.stream().anyMatch(r -> r.outcome() == GuardrailOutcome.NEEDS_SECOND_APPROVAL);
        return new Evaluation(results, blocked, drift);
    }

    static GuardrailResult offerUnchanged(OfferState s) {
        UUID id = s.bound().offerId();
        int v = s.bound().version();
        String name = name(s);
        Offer offer = s.offer();
        if (offer == null || s.boundVersion() == null) {
            return fail(GuardrailResult.OFFER_UNCHANGED, id, null, "Offer " + id + " no longer exists");
        }
        if (offer.currentVersion() != v) {
            return fail(GuardrailResult.OFFER_UNCHANGED, id, null, name + " was edited after approval: the run is bound to version "
                    + v + " but the offer is now at version " + offer.currentVersion() + " (" + offer.status() + ")");
        }
        if (offer.status() != OfferStatus.LIVE || !Objects.equals(offer.liveVersion(), v)) {
            return fail(GuardrailResult.OFFER_UNCHANGED, id, null, name + " is " + offer.status()
                    + "; version " + v + " must be live in Marketing Cloud");
        }
        Approval approval = s.approval();
        if (approval == null || !approval.contentHash().equals(s.bound().contentHash())) {
            return fail(GuardrailResult.OFFER_UNCHANGED, id, null, name + ": the approval of version " + v
                    + " does not match the content hash the run is bound to");
        }
        if (!ContentHasher.sha256Hex(s.boundVersion().draft()).equals(s.bound().contentHash())) {
            return fail(GuardrailResult.OFFER_UNCHANGED, id, null, name + ": stored content of version " + v
                    + " no longer matches its approved hash");
        }
        return pass(GuardrailResult.OFFER_UNCHANGED, id, null, name + ": version " + v + " is approved and live, hash "
                + s.bound().contentHash().substring(0, 12));
    }

    static GuardrailResult activeWindow(OfferState s, LocalDate sendDate) {
        UUID id = s.bound().offerId();
        if (s.boundVersion() == null) {
            return fail(GuardrailResult.ACTIVE_WINDOW, id, null, "Offer " + id + " no longer exists");
        }
        OfferContent c = s.boundVersion().draft().content();
        boolean active = !sendDate.isBefore(c.startDate()) && !sendDate.isAfter(c.endDate());
        String detail = name(s) + " runs " + c.startDate() + " to " + c.endDate();
        return active ? pass(GuardrailResult.ACTIVE_WINDOW, id, null, detail)
                : fail(GuardrailResult.ACTIVE_WINDOW, id, null, detail + ", not on the send date " + sendDate);
    }

    static GuardrailResult drift(RunAudience a, BigDecimal thresholdPercent) {
        if (a.previousRowCount() == null) {
            return pass(GuardrailResult.AUDIENCE_DRIFT, a.offerId(), a.channel(),
                    a.rowCount() + " customers; first delivery, no baseline");
        }
        long previous = a.previousRowCount();
        long current = a.rowCount();
        if (previous == 0) {
            return current == 0
                    ? pass(GuardrailResult.AUDIENCE_DRIFT, a.offerId(), a.channel(), "0 customers, as last time")
                    : new GuardrailResult(GuardrailResult.AUDIENCE_DRIFT, GuardrailOutcome.NEEDS_SECOND_APPROVAL,
                    a.offerId(), a.channel(), current + " customers against 0 last time");
        }
        BigDecimal percent = BigDecimal.valueOf(Math.abs(current - previous) * 100)
                .divide(BigDecimal.valueOf(previous), 1, RoundingMode.HALF_UP);
        String detail = current + " customers against " + previous + " last time (" + (current >= previous ? "+" : "-")
                + percent.toPlainString() + "%, threshold " + thresholdPercent.stripTrailingZeros().toPlainString() + "%)";
        return percent.compareTo(thresholdPercent) > 0
                ? new GuardrailResult(GuardrailResult.AUDIENCE_DRIFT, GuardrailOutcome.NEEDS_SECOND_APPROVAL, a.offerId(),
                a.channel(), detail)
                : pass(GuardrailResult.AUDIENCE_DRIFT, a.offerId(), a.channel(), detail);
    }

    private static String name(OfferState s) {
        return s.boundVersion() == null ? "Offer " + s.bound().offerId()
                : "\"" + s.boundVersion().draft().content().name() + "\"";
    }

    private static GuardrailResult pass(String code, UUID offerId, String channel, String detail) {
        return new GuardrailResult(code, GuardrailOutcome.PASS, offerId, channel, detail);
    }

    private static GuardrailResult fail(String code, UUID offerId, String channel, String detail) {
        return new GuardrailResult(code, GuardrailOutcome.FAIL, offerId, channel, detail);
    }
}
