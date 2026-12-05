package dev.vineel.offers.persistence;

import dev.vineel.offers.application.OutboxRepository;
import dev.vineel.offers.domain.OutboxEvent;
import dev.vineel.offers.domain.OutboxStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** JDBC storage for the transactional outbox. */
@Repository
public class JdbcOutboxRepository implements OutboxRepository {

    private static final String COLUMNS = """
            event_id, event_type, offer_id, offer_version, idempotency_key, payload, status, attempts,
            last_error, request_id, created_at, updated_at
            """;

    private final JdbcClient jdbc;

    public JdbcOutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(OutboxEvent event) {
        jdbc.sql("INSERT INTO outbox (" + COLUMNS + """
                        ) VALUES (:eventId, :eventType, :offerId, :offerVersion, :idempotencyKey, :payload, :status,
                                  :attempts, :lastError, :requestId, :createdAt, :updatedAt)
                        """)
                .param("eventId", event.eventId())
                .param("eventType", event.eventType())
                .param("offerId", event.offerId())
                .param("offerVersion", event.offerVersion())
                .param("idempotencyKey", event.idempotencyKey())
                .param("payload", event.payload())
                .param("status", event.status().name())
                .param("attempts", event.attempts())
                .param("lastError", event.lastError(), Types.VARCHAR)
                .param("requestId", event.requestId(), Types.VARCHAR)
                .param("createdAt", event.createdAt())
                .param("updatedAt", event.updatedAt())
                .update();
    }

    @Override
    public Optional<OutboxEvent> find(UUID eventId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM outbox WHERE event_id = :eventId")
                .param("eventId", eventId)
                .query(JdbcOutboxRepository::mapEvent)
                .optional();
    }

    @Override
    public List<OutboxEvent> findPending(int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM outbox WHERE status = :status ORDER BY id LIMIT :limit")
                .param("status", OutboxStatus.PENDING.name())
                .param("limit", limit)
                .query(JdbcOutboxRepository::mapEvent)
                .list();
    }

    @Override
    public boolean update(OutboxEvent updated, OutboxStatus expectedStatus) {
        int rows = jdbc.sql("""
                        UPDATE outbox
                        SET status = :status, attempts = :attempts, last_error = :lastError, updated_at = :updatedAt
                        WHERE event_id = :eventId AND status = :expectedStatus
                        """)
                .param("status", updated.status().name())
                .param("attempts", updated.attempts())
                .param("lastError", updated.lastError(), Types.VARCHAR)
                .param("updatedAt", updated.updatedAt())
                .param("eventId", updated.eventId())
                .param("expectedStatus", expectedStatus.name())
                .update();
        return rows == 1;
    }

    private static OutboxEvent mapEvent(ResultSet rs, int rowNum) throws SQLException {
        return new OutboxEvent(
                rs.getObject("event_id", UUID.class),
                rs.getString("event_type"),
                rs.getObject("offer_id", UUID.class),
                rs.getInt("offer_version"),
                rs.getString("idempotency_key"),
                rs.getString("payload"),
                OutboxStatus.valueOf(rs.getString("status")),
                rs.getInt("attempts"),
                rs.getString("last_error"),
                rs.getString("request_id"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }
}
