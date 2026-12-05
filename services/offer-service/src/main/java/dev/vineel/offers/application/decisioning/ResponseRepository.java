package dev.vineel.offers.application.decisioning;

import dev.vineel.offers.domain.decisioning.ResponseEvent;
import dev.vineel.offers.domain.decisioning.ResponseType;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Storage for response events and consent withdrawals. */
public interface ResponseRepository {

    record HistoryRow(String customerKey, String channel, ResponseType type, OffsetDateTime occurredAt,
                      String productCode) {
    }

    record Revocation(String customerKey, String channel, OffsetDateTime revokedAt) {
    }

    record ResponseCount(UUID offerId, String channel, ResponseType type, long count) {
    }

    boolean exists(String eventId);

    void insert(ResponseEvent event, OffsetDateTime receivedAt);

    /** Records that the customer withdrew consent for the channel; keeps the latest withdrawal time. */
    void revokeConsent(String customerKey, String channel, OffsetDateTime revokedAt, String eventId);

    /**
     * SENT events in [sentFrom, until) and APPLIED events in [appliedFrom, until),
     * ordered by customer key, time and event id.
     */
    List<HistoryRow> history(OffsetDateTime sentFrom, OffsetDateTime appliedFrom, OffsetDateTime until);

    /** Every withdrawn consent, ordered by customer key and channel. */
    List<Revocation> revocations();

    List<ResponseCount> countsForRun(UUID runId);
}
