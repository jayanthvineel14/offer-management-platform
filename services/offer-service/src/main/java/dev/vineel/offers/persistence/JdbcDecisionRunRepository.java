package dev.vineel.offers.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.vineel.offers.application.decisioning.DecisionRunRepository;
import dev.vineel.offers.domain.decisioning.AudienceStatus;
import dev.vineel.offers.domain.decisioning.DecisionRun;
import dev.vineel.offers.domain.decisioning.DecisionRunStatus;
import dev.vineel.offers.domain.decisioning.GuardrailResult;
import dev.vineel.offers.domain.decisioning.RunAudience;
import dev.vineel.offers.domain.decisioning.RunOffer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** JDBC storage for decision runs. Guardrail results are kept as a JSON document on the run. */
@Repository
public class JdbcDecisionRunRepository implements DecisionRunRepository {

    private static final String RUN_COLUMNS = """
            id, status, send_date, campaign_salt, requested_by, requested_at, manifest_json, manifest_sha256,
            summary_json, guardrails_json, drift_breached, claimed_at, approved_by, approved_at, failure_reason, updated_at
            """;
    private static final String AUDIENCE_COLUMNS = """
            run_id, offer_id, channel, file_name, file_sha256, row_count, previous_row_count, status, event_id,
            expected_rows, accepted_rows, last_error, updated_at
            """;
    private static final TypeReference<List<GuardrailResult>> GUARDRAILS = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcDecisionRunRepository(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Runs are inserted when requested, before anything is claimed, approved or
     * decided, so those columns start NULL.
     */
    @Override
    public void insert(DecisionRun run) {
        if (run.claimedAt() != null || run.approvedAt() != null || run.summaryJson() != null) {
            throw new IllegalArgumentException("Only newly requested runs can be inserted");
        }
        jdbc.sql("""
                        INSERT INTO decision_runs (id, status, send_date, campaign_salt, requested_by, requested_at,
                                                   manifest_json, manifest_sha256, drift_breached, updated_at)
                        VALUES (:id, :status, :sendDate, :salt, :requestedBy, :requestedAt, :manifestJson, :manifestSha256,
                                :driftBreached, :updatedAt)
                        """)
                .param("id", run.id())
                .param("status", run.status().name())
                .param("sendDate", run.sendDate())
                .param("salt", run.campaignSalt())
                .param("requestedBy", run.requestedBy())
                .param("requestedAt", run.requestedAt())
                .param("manifestJson", run.manifestJson())
                .param("manifestSha256", run.manifestSha256())
                .param("driftBreached", run.driftBreached())
                .param("updatedAt", run.updatedAt())
                .update();
    }

    @Override
    public void insertOffers(List<RunOffer> offers) {
        for (RunOffer o : offers) {
            jdbc.sql("""
                            INSERT INTO decision_run_offers (run_id, offer_id, offer_version, content_hash)
                            VALUES (:runId, :offerId, :version, :hash)
                            """)
                    .param("runId", o.runId())
                    .param("offerId", o.offerId())
                    .param("version", o.version())
                    .param("hash", o.contentHash())
                    .update();
        }
    }

    @Override
    public Optional<DecisionRun> find(UUID id) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM decision_runs WHERE id = :id")
                .param("id", id)
                .query(this::mapRun)
                .optional();
    }

    @Override
    public List<DecisionRun> findRecent(int limit) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM decision_runs ORDER BY requested_at DESC, id LIMIT :limit")
                .param("limit", limit)
                .query(this::mapRun)
                .list();
    }

    @Override
    public List<RunOffer> findOffers(UUID runId) {
        return jdbc.sql("""
                        SELECT run_id, offer_id, offer_version, content_hash FROM decision_run_offers
                        WHERE run_id = :runId ORDER BY offer_id
                        """)
                .param("runId", runId)
                .query((rs, n) -> new RunOffer(rs.getObject("run_id", UUID.class), rs.getObject("offer_id", UUID.class),
                        rs.getInt("offer_version"), rs.getString("content_hash")))
                .list();
    }

    @Override
    public Optional<DecisionRun> findClaimable(OffsetDateTime claimedBefore) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + """
                         FROM decision_runs
                        WHERE status = 'REQUESTED' OR (status = 'RUNNING' AND claimed_at < :claimedBefore)
                        ORDER BY requested_at, id LIMIT 1
                        """)
                .param("claimedBefore", claimedBefore)
                .query(this::mapRun)
                .optional();
    }

    @Override
    public boolean claim(UUID id, DecisionRunStatus expectedStatus, OffsetDateTime expectedClaimedAt, OffsetDateTime now) {
        String claimCheck = expectedClaimedAt == null ? "claimed_at IS NULL" : "claimed_at = :expectedClaimedAt";
        JdbcClient.StatementSpec spec = jdbc.sql("""
                        UPDATE decision_runs SET status = 'RUNNING', claimed_at = :now, updated_at = :now
                        WHERE id = :id AND status = :expectedStatus AND\s""" + claimCheck)
                .param("now", now)
                .param("id", id)
                .param("expectedStatus", expectedStatus.name());
        if (expectedClaimedAt != null) {
            spec = spec.param("expectedClaimedAt", expectedClaimedAt);
        }
        return spec.update() == 1;
    }

    @Override
    public boolean update(DecisionRun run, DecisionRunStatus expectedStatus) {
        int rows = jdbc.sql("""
                        UPDATE decision_runs
                        SET status = :status, summary_json = :summaryJson, guardrails_json = :guardrailsJson,
                            drift_breached = :driftBreached, approved_by = :approvedBy, approved_at =\s"""
                        + orNull("approvedAt", run.approvedAt()) + """
                        , failure_reason = :failureReason, updated_at = :updatedAt
                        WHERE id = :id AND status = :expectedStatus
                        """)
                .param("status", run.status().name())
                .param("summaryJson", run.summaryJson(), Types.VARCHAR)
                .param("guardrailsJson", toJson(run.guardrails()), Types.VARCHAR)
                .param("driftBreached", run.driftBreached())
                .param("approvedBy", run.approvedBy(), Types.VARCHAR)
                .param("approvedAt", run.approvedAt())
                .param("failureReason", run.failureReason(), Types.VARCHAR)
                .param("updatedAt", run.updatedAt())
                .param("id", run.id())
                .param("expectedStatus", expectedStatus.name())
                .update();
        return rows == 1;
    }

    /** Audiences are inserted when the result arrives, before any delivery event exists. */
    @Override
    public void insertAudiences(List<RunAudience> audiences) {
        for (RunAudience a : audiences) {
            if (a.eventId() != null) {
                throw new IllegalArgumentException("Audiences are inserted before delivery is queued");
            }
            jdbc.sql("""
                            INSERT INTO decision_run_audiences (run_id, offer_id, channel, file_name, file_sha256, row_count,
                                                                previous_row_count, status, updated_at)
                            VALUES (:runId, :offerId, :channel, :fileName, :fileSha256, :rowCount, :previousRowCount,
                                    :status, :updatedAt)
                            """)
                    .param("runId", a.runId())
                    .param("offerId", a.offerId())
                    .param("channel", a.channel())
                    .param("fileName", a.fileName())
                    .param("fileSha256", a.fileSha256())
                    .param("rowCount", a.rowCount())
                    .param("previousRowCount", a.previousRowCount(), Types.BIGINT)
                    .param("status", a.status().name())
                    .param("updatedAt", a.updatedAt())
                    .update();
        }
    }

    @Override
    public List<RunAudience> findAudiences(UUID runId) {
        return jdbc.sql("SELECT " + AUDIENCE_COLUMNS + " FROM decision_run_audiences WHERE run_id = :runId ORDER BY offer_id, channel")
                .param("runId", runId)
                .query(JdbcDecisionRunRepository::mapAudience)
                .list();
    }

    @Override
    public Optional<RunAudience> findAudienceByEvent(UUID eventId) {
        return jdbc.sql("SELECT " + AUDIENCE_COLUMNS + " FROM decision_run_audiences WHERE event_id = :eventId")
                .param("eventId", eventId)
                .query(JdbcDecisionRunRepository::mapAudience)
                .optional();
    }

    @Override
    public boolean updateAudience(RunAudience a, AudienceStatus expectedStatus) {
        int rows = jdbc.sql("""
                        UPDATE decision_run_audiences
                        SET status = :status, event_id =\s""" + orNull("eventId", a.eventId()) + """
                        , expected_rows = :expectedRows, accepted_rows = :acceptedRows, last_error = :lastError,
                          updated_at = :updatedAt
                        WHERE run_id = :runId AND offer_id = :offerId AND channel = :channel AND status = :expectedStatus
                        """)
                .param("status", a.status().name())
                .param("eventId", a.eventId())
                .param("expectedRows", a.expectedRows(), Types.BIGINT)
                .param("acceptedRows", a.acceptedRows(), Types.BIGINT)
                .param("lastError", a.lastError(), Types.VARCHAR)
                .param("updatedAt", a.updatedAt())
                .param("runId", a.runId())
                .param("offerId", a.offerId())
                .param("channel", a.channel())
                .param("expectedStatus", expectedStatus.name())
                .update();
        return rows == 1;
    }

    @Override
    public Optional<Long> lastDeliveredRowCount(UUID offerId, String channel, UUID excludingRunId) {
        return jdbc.sql("""
                        SELECT a.row_count FROM decision_run_audiences a
                        JOIN decision_runs r ON r.id = a.run_id
                        WHERE a.offer_id = :offerId AND a.channel = :channel AND a.status = 'DELIVERED' AND a.run_id <> :runId
                        ORDER BY r.requested_at DESC, r.id LIMIT 1
                        """)
                .param("offerId", offerId)
                .param("channel", channel)
                .param("runId", excludingRunId)
                .query(Long.class)
                .optional();
    }

    /**
     * The SQL for a nullable UUID or timestamp: a NULL literal when the value is
     * null, so the statement never binds an untyped null, which PostgreSQL and
     * H2 resolve differently.
     */
    private static String orNull(String parameter, Object value) {
        return value == null ? "NULL" : ":" + parameter;
    }

    private DecisionRun mapRun(ResultSet rs, int rowNum) throws SQLException {
        return new DecisionRun(
                rs.getObject("id", UUID.class),
                DecisionRunStatus.valueOf(rs.getString("status")),
                rs.getObject("send_date", LocalDate.class),
                rs.getString("campaign_salt"),
                rs.getString("requested_by"),
                rs.getObject("requested_at", OffsetDateTime.class),
                rs.getString("manifest_json"),
                rs.getString("manifest_sha256"),
                rs.getString("summary_json"),
                fromJson(rs.getString("guardrails_json")),
                rs.getBoolean("drift_breached"),
                rs.getObject("claimed_at", OffsetDateTime.class),
                rs.getString("approved_by"),
                rs.getObject("approved_at", OffsetDateTime.class),
                rs.getString("failure_reason"),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private static RunAudience mapAudience(ResultSet rs, int rowNum) throws SQLException {
        return new RunAudience(
                rs.getObject("run_id", UUID.class),
                rs.getObject("offer_id", UUID.class),
                rs.getString("channel"),
                rs.getString("file_name"),
                rs.getString("file_sha256"),
                rs.getLong("row_count"),
                rs.getObject("previous_row_count", Long.class),
                AudienceStatus.valueOf(rs.getString("status")),
                rs.getObject("event_id", UUID.class),
                rs.getObject("expected_rows", Long.class),
                rs.getObject("accepted_rows", Long.class),
                rs.getString("last_error"),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private String toJson(List<GuardrailResult> guardrails) {
        try {
            return json.writeValueAsString(guardrails);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize guardrail results", e);
        }
    }

    private List<GuardrailResult> fromJson(String text) {
        if (text == null) {
            return List.of();
        }
        try {
            return json.readValue(text, GUARDRAILS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored guardrail results are not readable", e);
        }
    }
}
