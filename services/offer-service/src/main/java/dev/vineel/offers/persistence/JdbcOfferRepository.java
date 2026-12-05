package dev.vineel.offers.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.vineel.offers.application.OfferRepository;
import dev.vineel.offers.domain.Approval;
import dev.vineel.offers.domain.Audience;
import dev.vineel.offers.domain.Offer;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferDraft;
import dev.vineel.offers.domain.OfferStatus;
import dev.vineel.offers.domain.OfferSummary;
import dev.vineel.offers.domain.OfferVersion;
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

/**
 * JDBC storage for offers. Versions keep the full content and audience as
 * JSON, plus the few columns lists and overlap checks query on.
 */
@Repository
public class JdbcOfferRepository implements OfferRepository {

    private static final String SUMMARY_SELECT = """
            SELECT o.id, o.status, o.current_version, o.updated_at,
                   v.name, v.product_code, v.start_date, v.end_date
            FROM offers o
            JOIN offer_versions v ON v.offer_id = o.id AND v.version = o.current_version
            """;

    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public JdbcOfferRepository(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public void insert(Offer offer) {
        jdbc.sql("""
                        INSERT INTO offers (id, status, current_version, live_version, created_by, created_at, updated_at)
                        VALUES (:id, :status, :currentVersion, :liveVersion, :createdBy, :createdAt, :updatedAt)
                        """)
                .param("id", offer.id())
                .param("status", offer.status().name())
                .param("currentVersion", offer.currentVersion())
                .param("liveVersion", offer.liveVersion(), Types.INTEGER)
                .param("createdBy", offer.createdBy())
                .param("createdAt", offer.createdAt())
                .param("updatedAt", offer.updatedAt())
                .update();
    }

    @Override
    public Optional<Offer> find(UUID id) {
        return jdbc.sql("""
                        SELECT id, status, current_version, live_version, created_by, created_at, updated_at
                        FROM offers WHERE id = :id
                        """)
                .param("id", id)
                .query(JdbcOfferRepository::mapOffer)
                .optional();
    }

    @Override
    public boolean update(Offer updated, int expectedVersion, OfferStatus expectedStatus) {
        int rows = jdbc.sql("""
                        UPDATE offers
                        SET status = :status, current_version = :currentVersion, live_version = :liveVersion,
                            updated_at = :updatedAt
                        WHERE id = :id AND current_version = :expectedVersion AND status = :expectedStatus
                        """)
                .param("status", updated.status().name())
                .param("currentVersion", updated.currentVersion())
                .param("liveVersion", updated.liveVersion(), Types.INTEGER)
                .param("updatedAt", updated.updatedAt())
                .param("id", updated.id())
                .param("expectedVersion", expectedVersion)
                .param("expectedStatus", expectedStatus.name())
                .update();
        return rows == 1;
    }

    @Override
    public void insertVersion(OfferVersion version) {
        OfferContent content = version.draft().content();
        jdbc.sql("""
                        INSERT INTO offer_versions (offer_id, version, name, product_code, start_date, end_date,
                                                    content_json, audience_json, content_hash, edited_by, created_at)
                        VALUES (:offerId, :version, :name, :productCode, :startDate, :endDate,
                                :contentJson, :audienceJson, :contentHash, :editedBy, :createdAt)
                        """)
                .param("offerId", version.offerId())
                .param("version", version.version())
                .param("name", content.name())
                .param("productCode", content.productCode())
                .param("startDate", content.startDate())
                .param("endDate", content.endDate())
                .param("contentJson", toJson(content))
                .param("audienceJson", toJson(version.draft().audience()))
                .param("contentHash", version.contentHash())
                .param("editedBy", version.editedBy())
                .param("createdAt", version.createdAt())
                .update();
    }

    @Override
    public Optional<OfferVersion> findVersion(UUID offerId, int version) {
        return jdbc.sql("""
                        SELECT offer_id, version, content_json, audience_json, content_hash, edited_by, created_at
                        FROM offer_versions WHERE offer_id = :offerId AND version = :version
                        """)
                .param("offerId", offerId)
                .param("version", version)
                .query(this::mapVersion)
                .optional();
    }

    @Override
    public void insertApproval(Approval approval) {
        jdbc.sql("""
                        INSERT INTO approvals (offer_id, version, content_hash, approved_by, approved_at)
                        VALUES (:offerId, :version, :contentHash, :approvedBy, :approvedAt)
                        """)
                .param("offerId", approval.offerId())
                .param("version", approval.version())
                .param("contentHash", approval.contentHash())
                .param("approvedBy", approval.approvedBy())
                .param("approvedAt", approval.approvedAt())
                .update();
    }

    @Override
    public Optional<Approval> findApproval(UUID offerId, int version) {
        return jdbc.sql("""
                        SELECT offer_id, version, content_hash, approved_by, approved_at
                        FROM approvals WHERE offer_id = :offerId AND version = :version
                        """)
                .param("offerId", offerId)
                .param("version", version)
                .query((rs, rowNum) -> new Approval(
                        rs.getObject("offer_id", UUID.class),
                        rs.getInt("version"),
                        rs.getString("content_hash"),
                        rs.getString("approved_by"),
                        rs.getObject("approved_at", OffsetDateTime.class)))
                .optional();
    }

    @Override
    public List<OfferSummary> findSummaries() {
        return jdbc.sql(SUMMARY_SELECT + "ORDER BY o.updated_at DESC, o.id")
                .query(JdbcOfferRepository::mapSummary)
                .list();
    }

    @Override
    public List<OfferSummary> findSummariesByProduct(String productCode) {
        return jdbc.sql(SUMMARY_SELECT + "WHERE v.product_code = :productCode ORDER BY v.start_date, o.id")
                .param("productCode", productCode)
                .query(JdbcOfferRepository::mapSummary)
                .list();
    }

    private static Offer mapOffer(ResultSet rs, int rowNum) throws SQLException {
        return new Offer(
                rs.getObject("id", UUID.class),
                OfferStatus.valueOf(rs.getString("status")),
                rs.getInt("current_version"),
                rs.getObject("live_version", Integer.class),
                rs.getString("created_by"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private OfferVersion mapVersion(ResultSet rs, int rowNum) throws SQLException {
        OfferDraft draft = new OfferDraft(
                fromJson(rs.getString("content_json"), OfferContent.class),
                fromJson(rs.getString("audience_json"), Audience.class));
        return new OfferVersion(
                rs.getObject("offer_id", UUID.class),
                rs.getInt("version"),
                draft,
                rs.getString("content_hash"),
                rs.getString("edited_by"),
                rs.getObject("created_at", OffsetDateTime.class));
    }

    private static OfferSummary mapSummary(ResultSet rs, int rowNum) throws SQLException {
        return new OfferSummary(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("product_code"),
                rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class),
                OfferStatus.valueOf(rs.getString("status")),
                rs.getInt("current_version"),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private String toJson(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize offer data", e);
        }
    }

    private <T> T fromJson(String text, Class<T> type) {
        try {
            return json.readValue(text, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored offer data is not readable as " + type.getSimpleName(), e);
        }
    }
}
