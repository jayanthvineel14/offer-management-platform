package dev.vineel.offers.application.decisioning;

import dev.vineel.offers.application.ConflictException;
import dev.vineel.offers.application.MakerCheckerViolationException;
import dev.vineel.offers.application.NotFoundException;
import dev.vineel.offers.application.OfferRepository;
import dev.vineel.offers.application.OutboxRepository;
import dev.vineel.offers.application.TransactionRunner;
import dev.vineel.offers.application.Users;
import dev.vineel.offers.application.ValidationException;
import dev.vineel.offers.domain.Approval;
import dev.vineel.offers.domain.CanonicalJson;
import dev.vineel.offers.domain.ContentHasher;
import dev.vineel.offers.domain.Offer;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferStatus;
import dev.vineel.offers.domain.OfferVersion;
import dev.vineel.offers.domain.OutboxEvent;
import dev.vineel.offers.domain.OutboxStatus;
import dev.vineel.offers.domain.Product;
import dev.vineel.offers.domain.ProductCatalog;
import dev.vineel.offers.domain.Violation;
import dev.vineel.offers.domain.decisioning.AudienceStatus;
import dev.vineel.offers.domain.decisioning.DecisionRun;
import dev.vineel.offers.domain.decisioning.DecisionRunStatus;
import dev.vineel.offers.domain.decisioning.GuardrailEvaluator;
import dev.vineel.offers.domain.decisioning.GuardrailOutcome;
import dev.vineel.offers.domain.decisioning.GuardrailResult;
import dev.vineel.offers.domain.decisioning.ManifestWriter;
import dev.vineel.offers.domain.decisioning.ResponseType;
import dev.vineel.offers.domain.decisioning.RunAudience;
import dev.vineel.offers.domain.decisioning.RunOffer;
import dev.vineel.offers.domain.decisioning.RunResult;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Decision runs from request to delivery.
 *
 * <ol>
 *   <li>A user requests a run for live offers and a send date. The run is bound
 *       to each offer's approved version and content hash, and its manifest is
 *       fixed.</li>
 *   <li>The decision engine claims the run, decides, and reports a result
 *       that must echo the manifest hash and the bound versions.</li>
 *   <li>Guardrails are evaluated. A failing guardrail blocks the run; audience
 *       drift beyond the threshold needs a second person to approve.</li>
 *   <li>On approval the bound offers are checked again, and one delivery event
 *       per audience goes into the transactional outbox for sync-worker.</li>
 *   <li>sync-worker reports each audience delivered or failed. One failure
 *       fails the run and withdraws the audiences not yet delivered.</li>
 * </ol>
 */
public final class DecisionRunService {

    public static final String EVENT_AUDIENCE_DELIVERY = "audience.delivery";
    public static final int MAX_OFFERS_PER_RUN = 20;
    static final int SENT_HISTORY_DAYS = 30;
    static final int APPLIED_HISTORY_DAYS = 90;
    private static final Pattern SALT = Pattern.compile("[a-z0-9-]{3,64}");
    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9._-]{1,200}");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private final DecisionRunRepository runs;
    private final OfferRepository offers;
    private final OutboxRepository outbox;
    private final ResponseRepository responses;
    private final TransactionRunner tx;
    private final Clock clock;
    private final ProductCatalog catalog;
    private final DecisioningSettings settings;
    private final int maxDeliveryAttempts;

    public DecisionRunService(DecisionRunRepository runs, OfferRepository offers, OutboxRepository outbox,
                              ResponseRepository responses, TransactionRunner tx, Clock clock, ProductCatalog catalog,
                              DecisioningSettings settings, int maxDeliveryAttempts) {
        this.runs = runs;
        this.offers = offers;
        this.outbox = outbox;
        this.responses = responses;
        this.tx = tx;
        this.clock = clock;
        this.catalog = catalog;
        this.settings = settings;
        this.maxDeliveryAttempts = maxDeliveryAttempts;
    }

    // ---- requesting and reading runs ---------------------------------

    /**
     * Requests a run. Every offer must be live on its current, approved
     * version, and active on the send date. A blank salt defaults to the
     * send month, so runs in the same month share a control group.
     */
    public DecisionRunDetails request(List<UUID> offerIds, LocalDate sendDate, String campaignSalt, String user) {
        String requester = Users.require(user);
        List<Violation> violations = new ArrayList<>();
        if (offerIds == null || offerIds.isEmpty()) {
            violations.add(new Violation("offerIds", "must contain at least one offer"));
        } else if (offerIds.size() > MAX_OFFERS_PER_RUN) {
            violations.add(new Violation("offerIds", "must contain at most " + MAX_OFFERS_PER_RUN + " offers"));
        }
        LocalDate today = today();
        if (sendDate == null) {
            violations.add(new Violation("sendDate", "is required"));
        } else if (sendDate.isBefore(today)) {
            violations.add(new Violation("sendDate", "must not be in the past"));
        }
        String salt = campaignSalt == null || campaignSalt.isBlank()
                ? (sendDate == null ? null : "campaign-" + sendDate.toString().substring(0, 7))
                : campaignSalt.trim();
        if (salt != null && !SALT.matcher(salt).matches()) {
            violations.add(new Violation("campaignSalt", "use 3-64 lower-case letters, digits and -"));
        }
        if (!violations.isEmpty()) {
            throw new ValidationException(violations);
        }
        return tx.inTransaction(() -> {
            List<ManifestWriter.ManifestOffer> bound = new ArrayList<>();
            Set<UUID> seen = new HashSet<>();
            for (int i = 0; i < offerIds.size(); i++) {
                String field = "offerIds[" + i + "]";
                UUID id = offerIds.get(i);
                if (!seen.add(id)) {
                    violations.add(new Violation(field, "duplicates an earlier offer"));
                    continue;
                }
                checkRunnable(id, sendDate, field, violations).ifPresent(bound::add);
            }
            if (!violations.isEmpty()) {
                throw new ValidationException(violations);
            }
            OffsetDateTime now = now();
            UUID runId = UUID.randomUUID();
            String manifest = ManifestWriter.write(runId, sendDate, salt, settings.policy(), bound);
            DecisionRun run = DecisionRun.requested(runId, sendDate, salt, requester, manifest, sha256(manifest), now);
            runs.insert(run);
            runs.insertOffers(bound.stream()
                    .map(m -> new RunOffer(runId, m.version().offerId(), m.version().version(), m.version().contentHash()))
                    .toList());
            return details(run);
        });
    }

    private Optional<ManifestWriter.ManifestOffer> checkRunnable(UUID id, LocalDate sendDate, String field,
                                                                 List<Violation> violations) {
        Optional<Offer> found = offers.find(id);
        if (found.isEmpty()) {
            violations.add(new Violation(field, "offer " + id + " does not exist"));
            return Optional.empty();
        }
        Offer offer = found.get();
        OfferVersion version = offers.findVersion(id, offer.currentVersion()).orElseThrow();
        OfferContent content = version.draft().content();
        String name = "\"" + content.name() + "\"";
        if (offer.status() != OfferStatus.LIVE) {
            violations.add(new Violation(field, name + " is " + offer.status() + "; only live offers can be decided"));
            return Optional.empty();
        }
        Optional<Approval> approval = offers.findApproval(id, version.version());
        String hash = ContentHasher.sha256Hex(version.draft());
        if (approval.isEmpty() || !approval.get().contentHash().equals(hash) || !hash.equals(version.contentHash())) {
            violations.add(new Violation(field, name + ": version " + version.version()
                    + " does not match its approved content hash"));
            return Optional.empty();
        }
        if (sendDate.isBefore(content.startDate()) || sendDate.isAfter(content.endDate())) {
            violations.add(new Violation(field, name + " runs " + content.startDate() + " to " + content.endDate()
                    + ", not on " + sendDate));
            return Optional.empty();
        }
        Optional<Product> product = catalog.find(content.productCode());
        if (product.isEmpty()) {
            violations.add(new Violation(field, name + " is for an unknown product " + content.productCode()));
            return Optional.empty();
        }
        return Optional.of(new ManifestWriter.ManifestOffer(version, product.get()));
    }

    public List<DecisionRun> list(int limit) {
        return runs.findRecent(Math.max(1, Math.min(limit, 100)));
    }

    public DecisionRunDetails get(UUID id) {
        return details(load(id));
    }

    // ---- engine side ---------------------------------------------------

    /** Claims the oldest waiting run, or one whose engine stopped answering. Empty when there is nothing to do. */
    public Optional<DecisionRun> claim() {
        return tx.inTransaction(() -> {
            OffsetDateTime now = now();
            Optional<DecisionRun> candidate = runs.findClaimable(now.minus(settings.claimLease()));
            if (candidate.isEmpty()) {
                return Optional.<DecisionRun>empty();
            }
            DecisionRun run = candidate.get();
            if (!runs.claim(run.id(), run.status(), run.claimedAt(), now)) {
                return Optional.<DecisionRun>empty();
            }
            return Optional.of(run.claimed(now));
        });
    }

    public String manifest(UUID id) {
        return load(id).manifestJson();
    }

    /**
     * Contact history for the engine as CSV: sends in the 30 days and
     * applications in the 90 days before the send date, plus every withdrawn
     * consent.
     */
    public String contactHistory(UUID id) {
        DecisionRun run = load(id);
        OffsetDateTime until = run.sendDate().atStartOfDay().atOffset(ZoneOffset.UTC);
        List<ResponseRepository.HistoryRow> rows = responses.history(
                until.minusDays(SENT_HISTORY_DAYS), until.minusDays(APPLIED_HISTORY_DAYS), until);
        StringBuilder csv = new StringBuilder("customer_key,channel,event_type,event_date,product_code\n");
        for (ResponseRepository.HistoryRow r : rows) {
            csv.append(r.customerKey()).append(',').append(r.channel()).append(',').append(r.type()).append(',')
                    .append(r.occurredAt().withOffsetSameInstant(ZoneOffset.UTC).toLocalDate()).append(',')
                    .append(r.productCode() == null ? "" : r.productCode()).append('\n');
        }
        for (ResponseRepository.Revocation r : responses.revocations()) {
            csv.append(r.customerKey()).append(',').append(r.channel()).append(',').append(ResponseType.UNSUBSCRIBED)
                    .append(',').append(r.revokedAt().withOffsetSameInstant(ZoneOffset.UTC).toLocalDate()).append(",\n");
        }
        return csv.toString();
    }

    /**
     * Records the engine's result. It must belong to this run's manifest and
     * cover exactly the bound offer versions; anything else is refused and the
     * run stays RUNNING until the engine reports a failure.
     */
    public DecisionRunDetails complete(UUID id, RunResult result, String summaryJson) {
        return tx.inTransaction(() -> {
            DecisionRun run = load(id);
            if (run.status() != DecisionRunStatus.RUNNING) {
                throw new ConflictException("run_not_running", "Run is " + run.status() + "; only a running run accepts a result");
            }
            if (!id.toString().equals(result.runId()) || !run.manifestSha256().equals(result.manifestSha256())) {
                throw new ConflictException("manifest_mismatch", "The result was not computed from this run's manifest");
            }
            List<RunOffer> bound = runs.findOffers(id);
            checkResultCoversBoundOffers(bound, result);
            OffsetDateTime now = now();
            List<RunAudience> audiences = new ArrayList<>();
            for (RunResult.AudienceFile f : result.files()) {
                Long previous = runs.lastDeliveredRowCount(f.offerId(), f.channel(), id).orElse(null);
                audiences.add(new RunAudience(id, f.offerId(), f.channel(), f.file(), f.sha256(), f.rows(), previous,
                        AudienceStatus.PENDING, null, null, null, null, now));
            }
            GuardrailEvaluator.Evaluation evaluation = GuardrailEvaluator.evaluate(offerStates(bound), run.sendDate(),
                    today(), result, audiences, settings.guardrails());
            DecisionRunStatus next = evaluation.blocked() ? DecisionRunStatus.BLOCKED : DecisionRunStatus.AWAITING_APPROVAL;
            runs.insertAudiences(audiences);
            DecisionRun completed = run.completed(next, summaryJson, evaluation.results(), evaluation.driftBreached(), now);
            compareAndSet(completed, DecisionRunStatus.RUNNING);
            return details(completed);
        });
    }

    private void checkResultCoversBoundOffers(List<RunOffer> bound, RunResult result) {
        Map<UUID, RunOffer> byId = new HashMap<>();
        bound.forEach(o -> byId.put(o.offerId(), o));
        Set<UUID> reported = new HashSet<>();
        for (RunResult.OfferResult o : result.offers()) {
            RunOffer expected = byId.get(o.offerId());
            if (expected == null || expected.version() != o.version() || !expected.contentHash().equals(o.contentHash())
                    || !reported.add(o.offerId())) {
                throw new ConflictException("result_mismatch", "The result names offer " + o.offerId() + " version "
                        + o.version() + ", which this run is not bound to");
            }
        }
        if (reported.size() != bound.size()) {
            throw new ConflictException("result_mismatch", "The result covers " + reported.size() + " of the run's "
                    + bound.size() + " offers");
        }
        Set<String> files = new HashSet<>();
        for (RunResult.AudienceFile f : result.files()) {
            if (!byId.containsKey(f.offerId()) || !FILE_NAME.matcher(f.file()).matches()
                    || !SHA256.matcher(f.sha256()).matches() || f.rows() < 0 || !files.add(f.offerId() + ":" + f.channel())) {
                throw new ConflictException("result_mismatch", "Audience file entry for offer " + f.offerId() + " on "
                        + f.channel() + " is not valid");
            }
        }
        for (RunOffer o : bound) {
            OfferVersion version = offers.findVersion(o.offerId(), o.version()).orElseThrow();
            for (String channel : version.draft().audience().channels()) {
                if (!files.contains(o.offerId() + ":" + channel)) {
                    throw new ConflictException("result_mismatch", "The result has no audience file for offer "
                            + o.offerId() + " on " + channel);
                }
            }
        }
    }

    /** Records that the engine could not finish the run. Repeating it, or reporting on a finished run, changes nothing. */
    public DecisionRun fail(UUID id, String reason) {
        return tx.inTransaction(() -> {
            DecisionRun run = load(id);
            if (run.status() != DecisionRunStatus.RUNNING) {
                return run;
            }
            DecisionRun failed = run.ended(DecisionRunStatus.FAILED, truncate(reason), now());
            compareAndSet(failed, DecisionRunStatus.RUNNING);
            return failed;
        });
    }

    // ---- approval and delivery ------------------------------------------

    private record ApprovalOutcome(DecisionRunDetails details, String rejection) {
    }

    /**
     * Releases a run for delivery. When an audience drifted beyond the
     * threshold, the person who requested the run cannot release it alone.
     * The bound offers, the send date and the seed list are checked again; if
     * any no longer holds, the run is REJECTED and 409 is returned.
     */
    public DecisionRunDetails approveDelivery(UUID id, String user) {
        String approver = Users.require(user);
        ApprovalOutcome outcome = tx.inTransaction(() -> {
            DecisionRun run = load(id);
            if (run.status() != DecisionRunStatus.AWAITING_APPROVAL) {
                throw new ConflictException("run_not_awaiting_approval",
                        "Run is " + run.status() + "; only a run awaiting approval can be released");
            }
            if (run.driftBreached() && approver.equalsIgnoreCase(run.requestedBy())) {
                throw new MakerCheckerViolationException("An audience changed size by more than "
                        + settings.guardrails().driftThresholdPercent().stripTrailingZeros().toPlainString()
                        + "% since its last delivery; someone other than " + run.requestedBy() + " must approve this run");
            }
            OffsetDateTime now = now();
            List<GuardrailResult> recheck = GuardrailEvaluator.deliveryReadiness(offerStates(runs.findOffers(id)),
                    run.sendDate(), today(), settings.guardrails());
            List<String> failures = recheck.stream()
                    .filter(r -> r.outcome() == GuardrailOutcome.FAIL)
                    .map(GuardrailResult::detail)
                    .toList();
            if (!failures.isEmpty()) {
                String reason = "Rejected at approval: " + String.join("; ", failures);
                DecisionRun rejected = run.ended(DecisionRunStatus.REJECTED, truncate(reason), now);
                compareAndSet(rejected, DecisionRunStatus.AWAITING_APPROVAL);
                return new ApprovalOutcome(details(rejected), reason);
            }
            boolean queued = false;
            for (RunAudience a : runs.findAudiences(id)) {
                if (a.rowCount() == 0) {
                    runs.updateAudience(a.settled(AudienceStatus.SKIPPED, 0L, null, now), AudienceStatus.PENDING);
                    continue;
                }
                long expected = a.rowCount() + settings.guardrails().seedKeys().size();
                OutboxEvent event = deliveryEvent(run, a, expected, approver, now);
                outbox.insert(event);
                runs.updateAudience(a.queued(event.eventId(), expected, now), AudienceStatus.PENDING);
                queued = true;
            }
            DecisionRun approved = run.approved(queued ? DecisionRunStatus.DELIVERING : DecisionRunStatus.DELIVERED,
                    approver, now);
            compareAndSet(approved, DecisionRunStatus.AWAITING_APPROVAL);
            return new ApprovalOutcome(details(approved), null);
        });
        if (outcome.rejection() != null) {
            throw new ConflictException("guardrail_failed", outcome.rejection());
        }
        return outcome.details();
    }

    public DecisionRunDetails cancel(UUID id, String user) {
        String who = Users.require(user);
        return tx.inTransaction(() -> {
            DecisionRun run = load(id);
            if (!run.status().cancellable()) {
                throw new ConflictException("run_not_cancellable", "Run is " + run.status() + " and can no longer be cancelled");
            }
            DecisionRun cancelled = run.ended(DecisionRunStatus.CANCELLED, "Cancelled by " + who, now());
            compareAndSet(cancelled, run.status());
            return details(cancelled);
        });
    }

    /**
     * sync-worker delivered an audience. {@code acceptedRows}, when given, is
     * what Marketing Cloud holds for it; a mismatch fails the delivery. The run
     * becomes DELIVERED when its last audience is.
     */
    public OutboxEvent acknowledgeDelivery(UUID eventId, Long acceptedRows) {
        return tx.inTransaction(() -> {
            OutboxEvent event = loadEvent(eventId);
            if (event.status() == OutboxStatus.SENT) {
                return event;
            }
            if (event.status() != OutboxStatus.PENDING) {
                throw new ConflictException("event_not_pending", "Event " + eventId + " is " + event.status());
            }
            RunAudience audience = runs.findAudienceByEvent(eventId)
                    .orElseThrow(() -> new IllegalStateException("No audience for delivery event " + eventId));
            OffsetDateTime now = now();
            if (acceptedRows != null && !acceptedRows.equals(audience.expectedRows())) {
                return failDelivery(event, audience, "Marketing Cloud holds " + acceptedRows + " rows, expected "
                        + audience.expectedRows(), event.attempts(), true, now);
            }
            OutboxEvent sent = event.markSent(now);
            if (!outbox.update(sent, OutboxStatus.PENDING)) {
                throw new ConflictException("concurrent_update", "Event " + eventId + " was changed by another request");
            }
            runs.updateAudience(audience.settled(AudienceStatus.DELIVERED, acceptedRows, null, now), AudienceStatus.QUEUED);
            boolean allDone = runs.findAudiences(audience.runId()).stream()
                    .allMatch(a -> a.status() == AudienceStatus.DELIVERED || a.status() == AudienceStatus.SKIPPED);
            DecisionRun run = load(audience.runId());
            if (allDone && run.status() == DecisionRunStatus.DELIVERING) {
                compareAndSet(run.withStatus(DecisionRunStatus.DELIVERED, now), DecisionRunStatus.DELIVERING);
            }
            return sent;
        });
    }

    /**
     * sync-worker could not deliver an audience. At the attempt limit, or for
     * a permanent failure such as a reconciliation mismatch, the audience and
     * the run fail and the run's other queued audiences are withdrawn.
     */
    public OutboxEvent recordDeliveryFailure(UUID eventId, String reason, int attempts, boolean permanent) {
        return tx.inTransaction(() -> {
            OutboxEvent event = loadEvent(eventId);
            if (event.status() != OutboxStatus.PENDING) {
                return event;
            }
            RunAudience audience = runs.findAudienceByEvent(eventId)
                    .orElseThrow(() -> new IllegalStateException("No audience for delivery event " + eventId));
            return failDelivery(event, audience, reason, attempts, permanent, now());
        });
    }

    private OutboxEvent failDelivery(OutboxEvent event, RunAudience audience, String reason, int attempts,
                                     boolean permanent, OffsetDateTime now) {
        int total = Math.max(event.attempts(), Math.max(0, attempts));
        boolean deadLetter = permanent || total >= maxDeliveryAttempts;
        String error = truncate(reason);
        OutboxEvent updated = event.recordFailure(deadLetter ? OutboxStatus.DEAD_LETTERED : OutboxStatus.PENDING,
                total, error, now);
        if (!outbox.update(updated, OutboxStatus.PENDING)) {
            throw new ConflictException("concurrent_update", "Event " + event.eventId() + " was changed by another request");
        }
        if (!deadLetter) {
            return updated;
        }
        runs.updateAudience(audience.settled(AudienceStatus.FAILED, null, error, now), AudienceStatus.QUEUED);
        for (RunAudience other : runs.findAudiences(audience.runId())) {
            if (other.status() != AudienceStatus.QUEUED || other.eventId() == null) {
                continue;
            }
            outbox.find(other.eventId())
                    .filter(e -> e.status() == OutboxStatus.PENDING)
                    .ifPresent(e -> outbox.update(e.recordFailure(OutboxStatus.CANCELLED, e.attempts(),
                            "Cancelled: another audience of the run failed", now), OutboxStatus.PENDING));
            runs.updateAudience(other.settled(AudienceStatus.CANCELLED, null,
                    "Cancelled: another audience of the run failed", now), AudienceStatus.QUEUED);
        }
        DecisionRun run = load(audience.runId());
        if (run.status() == DecisionRunStatus.DELIVERING) {
            compareAndSet(run.ended(DecisionRunStatus.FAILED, truncate("Delivery of offer " + audience.offerId() + " on "
                    + audience.channel() + " failed: " + error), now), DecisionRunStatus.DELIVERING);
        }
        return updated;
    }

    private OutboxEvent deliveryEvent(DecisionRun run, RunAudience a, long expected, String approver,
                                      OffsetDateTime now) {
        UUID eventId = UUID.randomUUID();
        RunOffer bound = runs.findOffers(run.id()).stream()
                .filter(o -> o.offerId().equals(a.offerId()))
                .findFirst()
                .orElseThrow();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId.toString());
        payload.put("eventType", EVENT_AUDIENCE_DELIVERY);
        payload.put("runId", run.id().toString());
        payload.put("offerId", a.offerId().toString());
        payload.put("offerVersion", bound.version());
        payload.put("contentHash", bound.contentHash());
        payload.put("channel", a.channel());
        payload.put("sendDate", run.sendDate());
        payload.put("file", run.id() + "/" + a.fileName());
        payload.put("fileSha256", a.fileSha256());
        payload.put("rows", a.rowCount());
        payload.put("seedKeys", settings.guardrails().seedKeys());
        payload.put("expectedRows", expected);
        payload.put("approvedBy", approver);
        String key = run.id() + ":" + a.offerId() + ":" + a.channel();
        return new OutboxEvent(eventId, EVENT_AUDIENCE_DELIVERY, a.offerId(), bound.version(), key,
                CanonicalJson.write(payload), OutboxStatus.PENDING, 0, null, null, now, now);
    }

    // ---- helpers ----------------------------------------------------------

    private List<GuardrailEvaluator.OfferState> offerStates(List<RunOffer> bound) {
        List<GuardrailEvaluator.OfferState> states = new ArrayList<>();
        for (RunOffer o : bound) {
            states.add(new GuardrailEvaluator.OfferState(o,
                    offers.find(o.offerId()).orElse(null),
                    offers.findVersion(o.offerId(), o.version()).orElse(null),
                    offers.findApproval(o.offerId(), o.version()).orElse(null)));
        }
        return states;
    }

    private DecisionRunDetails details(DecisionRun run) {
        List<DecisionRunDetails.OfferView> views = new ArrayList<>();
        for (RunOffer o : runs.findOffers(run.id())) {
            Optional<OfferVersion> version = offers.findVersion(o.offerId(), o.version());
            views.add(new DecisionRunDetails.OfferView(o.offerId(), o.version(), o.contentHash(),
                    version.map(v -> v.draft().content().name()).orElse(null),
                    version.map(v -> v.draft().content().productCode()).orElse(null),
                    version.map(v -> v.draft().audience().channels()).orElse(List.of())));
        }
        return new DecisionRunDetails(run, views, runs.findAudiences(run.id()), responses.countsForRun(run.id()));
    }

    private void compareAndSet(DecisionRun updated, DecisionRunStatus expected) {
        if (!runs.update(updated, expected)) {
            throw new ConflictException("concurrent_update", "Run " + updated.id() + " was changed by another request; reload and retry");
        }
    }

    private DecisionRun load(UUID id) {
        return runs.find(id).orElseThrow(() -> new NotFoundException("Decision run " + id + " not found"));
    }

    private OutboxEvent loadEvent(UUID eventId) {
        return outbox.find(eventId).orElseThrow(() -> new NotFoundException("Outbox event " + eventId + " not found"));
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private static String truncate(String reason) {
        if (reason == null || reason.isBlank()) {
            return "no reason given";
        }
        return reason.length() <= 1000 ? reason : reason.substring(0, 1000);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
