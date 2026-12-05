package dev.vineel.offers.application.decisioning;

import dev.vineel.offers.application.OfferRepository;
import dev.vineel.offers.application.TransactionRunner;
import dev.vineel.offers.application.ValidationException;
import dev.vineel.offers.domain.Offer;
import dev.vineel.offers.domain.OfferValidator;
import dev.vineel.offers.domain.Violation;
import dev.vineel.offers.domain.decisioning.ResponseEvent;
import dev.vineel.offers.domain.decisioning.ResponseType;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Takes in response events from the delivery platform. Sends and
 * applications feed the next run's contact-frequency and product-holding
 * checks; an unsubscribe withdraws consent for the channel in every later run.
 * Events are idempotent by id, so a replayed batch is harmless.
 */
public final class ResponseService {

    public static final int MAX_BATCH = 1_000;
    private static final Pattern EVENT_ID = Pattern.compile("[A-Za-z0-9._:-]{1,100}");
    private static final Pattern CUSTOMER_KEY = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Duration MAX_CLOCK_SKEW = Duration.ofHours(1);

    public record Incoming(String eventId, String customerKey, String channel, ResponseType type,
                           OffsetDateTime occurredAt, UUID offerId, UUID runId) {
    }

    public record IngestResult(int accepted, int duplicates) {
    }

    private final ResponseRepository responses;
    private final OfferRepository offers;
    private final TransactionRunner tx;
    private final Clock clock;

    public ResponseService(ResponseRepository responses, OfferRepository offers, TransactionRunner tx, Clock clock) {
        this.responses = responses;
        this.offers = offers;
        this.tx = tx;
        this.clock = clock;
    }

    public IngestResult ingest(List<Incoming> events) {
        if (events == null || events.isEmpty() || events.size() > MAX_BATCH) {
            throw new ValidationException(List.of(new Violation("events", "must contain 1 to " + MAX_BATCH + " events")));
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        return tx.inTransaction(() -> {
            List<Violation> violations = new ArrayList<>();
            Map<UUID, Optional<String>> productByOffer = new HashMap<>();
            List<ResponseEvent> valid = new ArrayList<>();
            for (int i = 0; i < events.size(); i++) {
                Incoming e = events.get(i);
                String path = "events[" + i + "]";
                int before = violations.size();
                if (e.eventId() == null || !EVENT_ID.matcher(e.eventId()).matches()) {
                    violations.add(new Violation(path + ".eventId", "use 1-100 characters of A-Z, a-z, 0-9 and . _ : -"));
                }
                if (e.customerKey() == null || !CUSTOMER_KEY.matcher(e.customerKey()).matches()) {
                    violations.add(new Violation(path + ".customerKey", "use 1-64 characters of A-Z, a-z, 0-9, _ and -"));
                }
                if (e.channel() == null || !OfferValidator.CHANNELS.contains(e.channel())) {
                    violations.add(new Violation(path + ".channel", "must be one of " + String.join(", ",
                            OfferValidator.CHANNELS.stream().sorted().toList())));
                }
                if (e.type() == null) {
                    violations.add(new Violation(path + ".type", "is required"));
                }
                if (e.occurredAt() == null) {
                    violations.add(new Violation(path + ".occurredAt", "is required"));
                } else if (e.occurredAt().isAfter(now.plus(MAX_CLOCK_SKEW))) {
                    violations.add(new Violation(path + ".occurredAt", "must not be in the future"));
                }
                String product = null;
                if (e.offerId() != null) {
                    Optional<String> code = productByOffer.computeIfAbsent(e.offerId(), this::productOf);
                    if (code.isEmpty()) {
                        violations.add(new Violation(path + ".offerId", "offer " + e.offerId() + " does not exist"));
                    }
                    product = code.orElse(null);
                } else if (e.type() == ResponseType.SENT || e.type() == ResponseType.APPLIED) {
                    violations.add(new Violation(path + ".offerId", "is required for " + e.type() + " events"));
                }
                if (violations.size() == before) {
                    valid.add(new ResponseEvent(e.eventId(), e.customerKey(), e.channel(), e.type(), e.occurredAt(),
                            e.offerId(), e.runId(), product));
                }
            }
            if (!violations.isEmpty()) {
                throw new ValidationException(violations);
            }
            int accepted = 0;
            int duplicates = 0;
            for (ResponseEvent e : valid) {
                if (responses.exists(e.eventId())) {
                    duplicates++;
                    continue;
                }
                responses.insert(e, now);
                if (e.type() == ResponseType.UNSUBSCRIBED) {
                    responses.revokeConsent(e.customerKey(), e.channel(), e.occurredAt(), e.eventId());
                }
                accepted++;
            }
            return new IngestResult(accepted, duplicates);
        });
    }

    private Optional<String> productOf(UUID offerId) {
        Optional<Offer> offer = offers.find(offerId);
        return offer.flatMap(o -> offers.findVersion(o.id(), o.currentVersion()))
                .map(v -> v.draft().content().productCode());
    }
}
