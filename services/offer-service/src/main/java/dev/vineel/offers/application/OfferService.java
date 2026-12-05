package dev.vineel.offers.application;

import dev.vineel.offers.domain.Approval;
import dev.vineel.offers.domain.CanonicalJson;
import dev.vineel.offers.domain.ContentHasher;
import dev.vineel.offers.domain.InvalidTransitionException;
import dev.vineel.offers.domain.Offer;
import dev.vineel.offers.domain.OfferAction;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferDraft;
import dev.vineel.offers.domain.OfferStateMachine;
import dev.vineel.offers.domain.OfferStatus;
import dev.vineel.offers.domain.OfferSummary;
import dev.vineel.offers.domain.OfferValidator;
import dev.vineel.offers.domain.OfferVersion;
import dev.vineel.offers.domain.OutboxEvent;
import dev.vineel.offers.domain.OutboxStatus;
import dev.vineel.offers.domain.OverlapChecker;
import dev.vineel.offers.domain.Violation;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * Use cases for authoring, approving and publishing offers, and for the
 * outbox relay. Framework-free: persistence and transactions are injected.
 */
public final class OfferService {

    public static final String EVENT_OFFER_PUBLISHED = "offer.published";
    public static final int MAX_PENDING_BATCH = 100;
    static final int MAX_USER_LENGTH = 100;
    static final int MAX_ERROR_LENGTH = 1000;

    private final OfferRepository offers;
    private final OutboxRepository outbox;
    private final TransactionRunner tx;
    private final Clock clock;
    private final OfferValidator validator;
    private final int maxDeliveryAttempts;

    public OfferService(OfferRepository offers, OutboxRepository outbox, TransactionRunner tx, Clock clock,
                        OfferValidator validator, int maxDeliveryAttempts) {
        if (maxDeliveryAttempts < 1) {
            throw new IllegalArgumentException("maxDeliveryAttempts must be at least 1");
        }
        this.offers = offers;
        this.outbox = outbox;
        this.tx = tx;
        this.clock = clock;
        this.validator = validator;
        this.maxDeliveryAttempts = maxDeliveryAttempts;
    }

    // ---- authoring ------------------------------------------------------

    public OfferDetails create(OfferDraft draft, String user) {
        String editor = requireUser(user);
        return tx.inTransaction(() -> {
            validate(draft, null);
            OffsetDateTime now = now();
            Offer offer = Offer.create(UUID.randomUUID(), editor, now);
            OfferVersion version = new OfferVersion(offer.id(), 1, draft, ContentHasher.sha256Hex(draft), editor, now);
            offers.insert(offer);
            offers.insertVersion(version);
            return new OfferDetails(offer, version, null);
        });
    }

    /**
     * Saves an edit as a new immutable version and moves the offer back to
     * DRAFT, which voids any approval of the previous version. Saving content
     * identical to the current version changes nothing.
     */
    public OfferDetails update(UUID id, OfferDraft draft, String user, String ifMatch) {
        String editor = requireUser(user);
        return tx.inTransaction(() -> {
            Offer offer = load(id);
            if (ifMatch != null) {
                checkVersion(offer, ifMatch);
            }
            validate(draft, id);
            OfferVersion current = loadVersion(id, offer.currentVersion());
            String hash = ContentHasher.sha256Hex(draft);
            if (hash.equals(current.contentHash())) {
                return details(offer, current);
            }
            if (!OfferStateMachine.allows(offer.status(), OfferAction.EDIT)) {
                throw new InvalidTransitionException(offer.status(), OfferAction.EDIT);
            }
            OffsetDateTime now = now();
            Offer updated = offer.nextVersion(now);
            compareAndSet(updated, offer);
            OfferVersion version = new OfferVersion(id, updated.currentVersion(), draft, hash, editor, now);
            offers.insertVersion(version);
            return new OfferDetails(updated, version, null);
        });
    }

    public OfferDetails submit(UUID id, String user) {
        requireUser(user);
        return tx.inTransaction(() -> {
            Offer offer = load(id);
            Offer updated = offer.apply(OfferAction.SUBMIT, now());
            compareAndSet(updated, offer);
            return details(updated, loadVersion(id, updated.currentVersion()));
        });
    }

    /**
     * Approves the current version. The approver must not be the person who
     * made that version (maker-checker), and the approval records the hash of
     * exactly what was reviewed.
     */
    public OfferDetails approve(UUID id, String user) {
        String approver = requireUser(user);
        return tx.inTransaction(() -> {
            Offer offer = load(id);
            OfferStateMachine.transition(offer.status(), OfferAction.APPROVE);
            OfferVersion version = loadVersion(id, offer.currentVersion());
            if (approver.equalsIgnoreCase(version.editedBy())) {
                throw new MakerCheckerViolationException(
                        approver + " made version " + version.version() + " and cannot approve it; a second person must approve");
            }
            String hash = ContentHasher.sha256Hex(version.draft());
            if (!hash.equals(version.contentHash())) {
                throw new ConflictException("content_hash_mismatch",
                        "Stored content of version " + version.version() + " does not match its recorded hash");
            }
            OffsetDateTime now = now();
            Offer updated = offer.apply(OfferAction.APPROVE, now);
            compareAndSet(updated, offer);
            Approval approval = new Approval(id, version.version(), hash, approver, now);
            offers.insertApproval(approval);
            return new OfferDetails(updated, version, approval);
        });
    }

    /**
     * Publishes the approved version. In one transaction the offer moves to
     * PUBLISHING and an {@code offer.published} event is written to the
     * outbox; the relay delivers it afterwards.
     */
    public PublishResult publish(UUID id, String ifMatch, String user, String requestId) {
        String publisher = requireUser(user);
        return tx.inTransaction(() -> {
            Offer offer = load(id);
            checkVersion(offer, ifMatch);
            if (offer.status() != OfferStatus.APPROVED) {
                throw new ConflictException("not_approved",
                        "Offer must be APPROVED to publish; it is " + offer.status());
            }
            Approval approval = offers.findApproval(id, offer.currentVersion())
                    .orElseThrow(() -> new ConflictException("not_approved",
                            "Version " + offer.currentVersion() + " has no approval"));
            OfferVersion version = loadVersion(id, offer.currentVersion());
            String currentHash = ContentHasher.sha256Hex(version.draft());
            if (!currentHash.equals(approval.contentHash())) {
                throw new ConflictException("approval_hash_mismatch",
                        "Content of version " + version.version() + " no longer matches the approved hash; it must be approved again");
            }

            OffsetDateTime now = now();
            Offer updated = offer.apply(OfferAction.PUBLISH, now);
            compareAndSet(updated, offer);
            UUID eventId = UUID.randomUUID();
            OutboxEvent event = new OutboxEvent(
                    eventId,
                    EVENT_OFFER_PUBLISHED,
                    id,
                    version.version(),
                    OutboxEvent.idempotencyKey(id, version.version()),
                    publishedPayload(eventId, version, approval, publisher, now),
                    OutboxStatus.PENDING,
                    0,
                    null,
                    requestId,
                    now,
                    now);
            outbox.insert(event);
            return new PublishResult(updated, event);
        });
    }

    // ---- queries --------------------------------------------------------

    public OfferDetails get(UUID id) {
        Offer offer = load(id);
        return details(offer, loadVersion(id, offer.currentVersion()));
    }

    public List<OfferSummary> list() {
        return offers.findSummaries();
    }

    public List<OfferSummary> overlaps(String productCode, LocalDate start, LocalDate end, UUID excludeOfferId) {
        if (productCode == null || productCode.isBlank() || start == null || end == null) {
            return List.of();
        }
        return OverlapChecker.conflicts(productCode, start, end, excludeOfferId,
                offers.findSummariesByProduct(productCode));
    }

    // ---- outbox relay ---------------------------------------------------

    public List<OutboxEvent> pendingEvents(int limit) {
        return outbox.findPending(Math.max(1, Math.min(limit, MAX_PENDING_BATCH)));
    }

    /**
     * Marks an event delivered and the offer LIVE. Acknowledging an event that
     * is already SENT returns it unchanged.
     */
    public OutboxEvent acknowledge(UUID eventId) {
        return tx.inTransaction(() -> {
            OutboxEvent event = loadEvent(eventId);
            if (event.status() == OutboxStatus.SENT) {
                return event;
            }
            if (event.status() == OutboxStatus.DEAD_LETTERED) {
                throw new ConflictException("event_dead_lettered",
                        "Event " + eventId + " was dead-lettered and cannot be acknowledged");
            }
            OffsetDateTime now = now();
            OutboxEvent sent = event.markSent(now);
            if (!outbox.update(sent, OutboxStatus.PENDING)) {
                throw concurrentUpdate("Event " + eventId);
            }
            settleOffer(event, OfferAction.CONFIRM_SYNC, now);
            return sent;
        });
    }

    /**
     * Records a failed delivery. {@code attempts} is the relay's running total
     * for the event; the stored count never goes down, so repeating a report
     * is harmless. At the attempt limit, or for a permanent failure, the event
     * is dead-lettered and the offer becomes SYNC_FAILED. Reports for events
     * that are no longer pending return them unchanged.
     */
    public OutboxEvent recordFailure(UUID eventId, String reason, int attempts, boolean permanent) {
        return tx.inTransaction(() -> {
            OutboxEvent event = loadEvent(eventId);
            if (event.status() != OutboxStatus.PENDING) {
                return event;
            }
            int total = Math.max(event.attempts(), Math.max(0, attempts));
            boolean deadLetter = permanent || total >= maxDeliveryAttempts;
            OffsetDateTime now = now();
            OutboxEvent updated = event.recordFailure(
                    deadLetter ? OutboxStatus.DEAD_LETTERED : OutboxStatus.PENDING, total, truncate(reason), now);
            if (!outbox.update(updated, OutboxStatus.PENDING)) {
                throw concurrentUpdate("Event " + eventId);
            }
            if (deadLetter) {
                settleOffer(event, OfferAction.FAIL_SYNC, now);
            }
            return updated;
        });
    }

    // ---- helpers --------------------------------------------------------

    private void settleOffer(OutboxEvent event, OfferAction action, OffsetDateTime now) {
        Offer offer = load(event.offerId());
        // Edits are refused while PUBLISHING, so the offer is still on the
        // published version unless its data was changed outside the service.
        if (offer.status() == OfferStatus.PUBLISHING && offer.currentVersion() == event.offerVersion()) {
            compareAndSet(offer.apply(action, now), offer);
        }
    }

    private void validate(OfferDraft draft, UUID excludeOfferId) {
        List<Violation> violations = new ArrayList<>(validator.validate(draft));
        if (violations.isEmpty()) {
            OfferContent c = draft.content();
            List<OfferSummary> conflicts = overlaps(c.productCode(), c.startDate(), c.endDate(), excludeOfferId);
            if (!conflicts.isEmpty()) {
                OfferSummary first = conflicts.get(0);
                violations.add(new Violation("startDate", "overlaps with \"" + first.name() + "\" ("
                        + first.startDate() + " to " + first.endDate() + ") for the same product"));
            }
        }
        if (!violations.isEmpty()) {
            throw new ValidationException(violations);
        }
    }

    private static void checkVersion(Offer offer, String ifMatch) {
        OptionalInt expected = ETags.parseVersion(ifMatch);
        if (expected.isEmpty()) {
            throw new PreconditionFailedException(
                    "If-Match must name the offer version, for example If-Match: " + ETags.of(offer.currentVersion()));
        }
        if (expected.getAsInt() != offer.currentVersion()) {
            throw new PreconditionFailedException("If-Match names version " + expected.getAsInt()
                    + " but the offer is at version " + offer.currentVersion());
        }
    }

    private void compareAndSet(Offer updated, Offer previous) {
        if (!offers.update(updated, previous.currentVersion(), previous.status())) {
            throw concurrentUpdate("Offer " + previous.id());
        }
    }

    private static ConflictException concurrentUpdate(String what) {
        return new ConflictException("concurrent_update", what + " was changed by another request; reload and retry");
    }

    private OfferDetails details(Offer offer, OfferVersion version) {
        return new OfferDetails(offer, version, offers.findApproval(offer.id(), version.version()).orElse(null));
    }

    private Offer load(UUID id) {
        return offers.find(id).orElseThrow(() -> new NotFoundException("Offer " + id + " not found"));
    }

    private OfferVersion loadVersion(UUID id, int version) {
        return offers.findVersion(id, version)
                .orElseThrow(() -> new IllegalStateException("Offer " + id + " is missing version " + version));
    }

    private OutboxEvent loadEvent(UUID eventId) {
        return outbox.find(eventId).orElseThrow(() -> new NotFoundException("Outbox event " + eventId + " not found"));
    }

    private static String requireUser(String user) {
        if (user == null || user.isBlank()) {
            throw new ValidationException(List.of(new Violation("X-User", "header is required")));
        }
        String trimmed = user.trim();
        if (trimmed.length() > MAX_USER_LENGTH) {
            throw new ValidationException(List.of(
                    new Violation("X-User", "must be at most " + MAX_USER_LENGTH + " characters")));
        }
        return trimmed;
    }

    private static String truncate(String reason) {
        if (reason == null || reason.isBlank()) {
            return "no reason given";
        }
        return reason.length() <= MAX_ERROR_LENGTH ? reason : reason.substring(0, MAX_ERROR_LENGTH);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(clock);
    }

    private static String publishedPayload(UUID eventId, OfferVersion version, Approval approval,
                                           String publisher, OffsetDateTime now) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId.toString());
        payload.put("eventType", EVENT_OFFER_PUBLISHED);
        payload.put("offerId", version.offerId().toString());
        payload.put("version", version.version());
        payload.put("contentHash", approval.contentHash());
        payload.put("approvedBy", approval.approvedBy());
        payload.put("publishedBy", publisher);
        payload.put("publishedAt", now.toInstant().toString());
        payload.put("offer", ContentHasher.contentMap(version.draft().content()));
        payload.put("audience", ContentHasher.audienceMap(version.draft().audience()));
        return CanonicalJson.write(payload);
    }
}
