package dev.vineel.offers.persistence;

import dev.vineel.offers.application.decisioning.ResponseRepository;
import dev.vineel.offers.domain.decisioning.ResponseEvent;
import dev.vineel.offers.domain.decisioning.ResponseType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** JDBC storage for response events and consent withdrawals. */
@Repository
public class JdbcResponseRepository implements ResponseRepository {

    private final JdbcClient jdbc;

    public JdbcResponseRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean exists(String eventId) {
        return jdbc.sql("SELECT COUNT(*) FROM response_events WHERE event_id = :eventId")
                .param("eventId", eventId)
                .query(Long.class)
                .single() > 0;
    }

    @Override
    public void insert(ResponseEvent e, OffsetDateTime receivedAt) {
        // Optional UUIDs are written as NULL literals so no untyped null is ever bound.
        jdbc.sql("""
                        INSERT INTO response_events (event_id, customer_key, channel, event_type, occurred_at, offer_id,
                                                     run_id, product_code, received_at)
                        VALUES (:eventId, :customerKey, :channel, :type, :occurredAt,\s"""
                        + (e.offerId() == null ? "NULL" : ":offerId") + ", "
                        + (e.runId() == null ? "NULL" : ":runId") + """
                        , :productCode, :receivedAt)
                        """)
                .param("eventId", e.eventId())
                .param("customerKey", e.customerKey())
                .param("channel", e.channel())
                .param("type", e.type().name())
                .param("occurredAt", e.occurredAt())
                .param("offerId", e.offerId())
                .param("runId", e.runId())
                .param("productCode", e.productCode(), Types.VARCHAR)
                .param("receivedAt", receivedAt)
                .update();
    }

    @Override
    public void revokeConsent(String customerKey, String channel, OffsetDateTime revokedAt, String eventId) {
        Optional<OffsetDateTime> existing = jdbc.sql("""
                        SELECT revoked_at FROM consent_revocations WHERE customer_key = :customerKey AND channel = :channel
                        """)
                .param("customerKey", customerKey)
                .param("channel", channel)
                .query((rs, n) -> rs.getObject("revoked_at", OffsetDateTime.class))
                .optional();
        if (existing.isEmpty()) {
            jdbc.sql("""
                            INSERT INTO consent_revocations (customer_key, channel, revoked_at, source_event_id)
                            VALUES (:customerKey, :channel, :revokedAt, :eventId)
                            """)
                    .param("customerKey", customerKey)
                    .param("channel", channel)
                    .param("revokedAt", revokedAt)
                    .param("eventId", eventId)
                    .update();
        } else if (existing.get().isBefore(revokedAt)) {
            jdbc.sql("""
                            UPDATE consent_revocations SET revoked_at = :revokedAt, source_event_id = :eventId
                            WHERE customer_key = :customerKey AND channel = :channel
                            """)
                    .param("revokedAt", revokedAt)
                    .param("eventId", eventId)
                    .param("customerKey", customerKey)
                    .param("channel", channel)
                    .update();
        }
    }

    @Override
    public List<HistoryRow> history(OffsetDateTime sentFrom, OffsetDateTime appliedFrom, OffsetDateTime until) {
        return jdbc.sql("""
                        SELECT customer_key, channel, event_type, occurred_at, product_code FROM response_events
                        WHERE occurred_at < :until
                          AND ((event_type = 'SENT' AND occurred_at >= :sentFrom)
                            OR (event_type = 'APPLIED' AND occurred_at >= :appliedFrom))
                        ORDER BY customer_key, occurred_at, event_id
                        """)
                .param("until", until)
                .param("sentFrom", sentFrom)
                .param("appliedFrom", appliedFrom)
                .query((rs, n) -> new HistoryRow(rs.getString("customer_key"), rs.getString("channel"),
                        ResponseType.valueOf(rs.getString("event_type")), rs.getObject("occurred_at", OffsetDateTime.class),
                        rs.getString("product_code")))
                .list();
    }

    @Override
    public List<Revocation> revocations() {
        return jdbc.sql("SELECT customer_key, channel, revoked_at FROM consent_revocations ORDER BY customer_key, channel")
                .query((rs, n) -> new Revocation(rs.getString("customer_key"), rs.getString("channel"),
                        rs.getObject("revoked_at", OffsetDateTime.class)))
                .list();
    }

    @Override
    public List<ResponseCount> countsForRun(UUID runId) {
        return jdbc.sql("""
                        SELECT offer_id, channel, event_type, COUNT(*) AS events FROM response_events
                        WHERE run_id = :runId
                        GROUP BY offer_id, channel, event_type
                        ORDER BY offer_id, channel, event_type
                        """)
                .param("runId", runId)
                .query((rs, n) -> new ResponseCount(rs.getObject("offer_id", UUID.class), rs.getString("channel"),
                        ResponseType.valueOf(rs.getString("event_type")), rs.getLong("events")))
                .list();
    }
}
