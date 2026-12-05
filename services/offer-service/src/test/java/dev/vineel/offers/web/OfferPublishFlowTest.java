package dev.vineel.offers.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.OffsetDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OfferPublishFlowTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcClient jdbc;

    private OfferApi api;

    @BeforeEach
    void setUp() {
        OfferApi.clean(jdbc);
        api = new OfferApi(mvc, json);
    }

    private long outboxRows(String offerId) {
        return jdbc.sql("SELECT COUNT(*) FROM outbox WHERE offer_id = :id")
                .param("id", UUID.fromString(offerId))
                .query(Long.class)
                .single();
    }

    private String offerStatus(String offerId) {
        return jdbc.sql("SELECT status FROM offers WHERE id = :id")
                .param("id", UUID.fromString(offerId))
                .query(String.class)
                .single();
    }

    @Test
    void publishWritesTheOutboxEventAndTheOfferGoesLiveOnAck() throws Exception {
        String id = api.approvedOffer();
        String approvedHash = api.read(api.fetch(id)).get("approval").get("contentHash").asText();

        JsonNode published = api.read(api.publish(id, OfferApi.MAKER, "\"1\"")
                .andExpect(status().isAccepted())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(header().string("Location", "/api/v1/offers/" + id))
                .andExpect(jsonPath("$.status").value("PUBLISHING"))
                .andExpect(jsonPath("$.idempotencyKey").value(id + ":1")));
        String eventId = published.get("eventId").asText();

        assertEquals("PUBLISHING", offerStatus(id));
        assertEquals(1L, outboxRows(id));
        assertEquals("PENDING", jdbc.sql("SELECT status FROM outbox WHERE event_id = :e")
                .param("e", UUID.fromString(eventId)).query(String.class).single());

        api.pending(10)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].eventId").value(eventId))
                .andExpect(jsonPath("$[0].eventType").value("offer.published"))
                .andExpect(jsonPath("$[0].offerVersion").value(1))
                .andExpect(jsonPath("$[0].payload.offerId").value(id))
                .andExpect(jsonPath("$[0].payload.contentHash").value(approvedHash))
                .andExpect(jsonPath("$[0].payload.offer.name").value("Spring Cashback"))
                .andExpect(jsonPath("$[0].payload.audience.segmentCode").value("MASS_RETAIL"));

        api.ack(eventId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SENT"));

        api.fetch(id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("LIVE"))
                .andExpect(jsonPath("$.liveVersion").value(1));
        api.pending(10).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void publishWithoutOrWithAStaleIfMatchIs412() throws Exception {
        String id = api.approvedOffer();

        api.publish(id, OfferApi.MAKER, null)
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("precondition_failed"));
        api.publish(id, OfferApi.MAKER, "\"2\"")
                .andExpect(status().isPreconditionFailed());

        assertEquals("APPROVED", offerStatus(id));
        assertEquals(0L, outboxRows(id));
    }

    @Test
    void publishingADraftIs409() throws Exception {
        String id = api.createOffer(OfferApi.springCashback());
        api.publish(id, OfferApi.MAKER, "\"1\"")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("not_approved"));
        assertEquals(0L, outboxRows(id));
    }

    @Test
    void anEditCreatesANewVersionAndVoidsTheApproval() throws Exception {
        String id = api.approvedOffer();
        String edited = OfferApi.offerJson("Spring Cashback", "CC-CASHBACK", "4.99", "2026-04-01", "2026-04-30");

        api.update(id, OfferApi.MAKER, "\"1\"", edited)
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"2\""))
                .andExpect(jsonPath("$.version").value(2))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.approval").doesNotExist());

        api.publish(id, OfferApi.MAKER, "\"1\"").andExpect(status().isPreconditionFailed());
        api.publish(id, OfferApi.MAKER, "\"2\"")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("not_approved"));
        assertEquals(0L, outboxRows(id));
    }

    @Test
    void contentThatNoLongerMatchesTheApprovedHashIs409() throws Exception {
        String id = api.approvedOffer();
        jdbc.sql("UPDATE offer_versions SET content_json = REPLACE(content_json, 'Spring Cashback', 'Spring Cashback XL') "
                        + "WHERE offer_id = :id")
                .param("id", UUID.fromString(id))
                .update();

        api.publish(id, OfferApi.MAKER, "\"1\"")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("approval_hash_mismatch"));
        assertEquals("APPROVED", offerStatus(id));
        assertEquals(0L, outboxRows(id));
    }

    @Test
    void theMakerCannotApproveTheirOwnVersion() throws Exception {
        String id = api.createOffer(OfferApi.springCashback());
        api.submit(id, OfferApi.MAKER).andExpect(status().isOk());

        api.approve(id, OfferApi.MAKER)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("maker_checker"));
        assertEquals("PENDING_APPROVAL", offerStatus(id));

        api.approve(id, OfferApi.CHECKER)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.approval.approvedBy").value(OfferApi.CHECKER))
                .andExpect(jsonPath("$.approval.version").value(1));
    }

    @Test
    void statusChangeAndOutboxInsertCommitOrRollBackTogether() throws Exception {
        String id = api.approvedOffer();
        // A row already holding this version's idempotency key makes the outbox
        // insert fail inside the publish transaction.
        OffsetDateTime now = OffsetDateTime.now();
        jdbc.sql("""
                        INSERT INTO outbox (event_id, event_type, offer_id, offer_version, idempotency_key, payload,
                                            status, attempts, created_at, updated_at)
                        VALUES (:eventId, 'offer.published', :offerId, 1, :key, '{}', 'SENT', 0, :now, :now)
                        """)
                .param("eventId", UUID.randomUUID())
                .param("offerId", UUID.fromString(id))
                .param("key", id + ":1")
                .param("now", now)
                .update();

        api.publish(id, OfferApi.MAKER, "\"1\"")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("constraint_violation"));

        assertEquals("APPROVED", offerStatus(id), "status change must roll back with the failed outbox insert");
        assertEquals(1L, outboxRows(id));
    }

    @Test
    void editsAreRefusedWhilePublishing() throws Exception {
        String id = api.approvedOffer();
        api.publish(id, OfferApi.MAKER, "\"1\"").andExpect(status().isAccepted());

        String edited = OfferApi.offerJson("Spring Cashback", "CC-CASHBACK", "4.99", "2026-04-01", "2026-04-30");
        api.update(id, OfferApi.MAKER, null, edited)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("invalid_transition"));
    }
}
