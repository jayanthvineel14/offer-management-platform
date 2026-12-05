package dev.vineel.offers.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OutboxRelayApiTest {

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

    private String offerStatusForEvent(String eventId) {
        return jdbc.sql("SELECT o.status FROM offers o JOIN outbox e ON e.offer_id = o.id WHERE e.event_id = :e")
                .param("e", UUID.fromString(eventId))
                .query(String.class)
                .single();
    }

    @Test
    void pendingEventsComeOldestFirstAndRespectTheLimit() throws Exception {
        String first = api.publishedEventId(OfferApi.springCashback());
        String second = api.publishedEventId(
                OfferApi.offerJson("Travel Spring", "CC-TRAVEL", "9.99", "2026-04-01", "2026-04-30"));

        api.pending(10)
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].eventId").value(first))
                .andExpect(jsonPath("$[1].eventId").value(second));
        api.pending(1)
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].eventId").value(first));
    }

    @Test
    void ackIsIdempotent() throws Exception {
        String eventId = api.publishedEventId(OfferApi.springCashback());

        api.ack(eventId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SENT"));
        api.ack(eventId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SENT"));

        assertEquals("LIVE", offerStatusForEvent(eventId));
        api.pending(10).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void failureBelowTheLimitKeepsTheEventPending() throws Exception {
        String eventId = api.publishedEventId(OfferApi.springCashback());

        api.fail(eventId, "{\"reason\": \"503 from Marketing Cloud\", \"attempts\": 2}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.attempts").value(2))
                .andExpect(jsonPath("$.lastError").value("503 from Marketing Cloud"));

        assertEquals("PUBLISHING", offerStatusForEvent(eventId));
        api.pending(10).andExpect(jsonPath("$[0].attempts").value(2));
    }

    @Test
    void failureAtTheLimitDeadLettersOnceAndMarksTheOfferSyncFailed() throws Exception {
        String eventId = api.publishedEventId(OfferApi.springCashback());
        String body = "{\"reason\": \"still failing\", \"attempts\": 3}";

        api.fail(eventId, body).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DEAD_LETTERED"));
        api.fail(eventId, body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEAD_LETTERED"))
                .andExpect(jsonPath("$.attempts").value(3));

        assertEquals("SYNC_FAILED", offerStatusForEvent(eventId));
        api.pending(10).andExpect(jsonPath("$.length()").value(0));
        api.ack(eventId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("event_dead_lettered"));
    }

    @Test
    void permanentFailureDeadLettersImmediately() throws Exception {
        String eventId = api.publishedEventId(OfferApi.springCashback());
        api.fail(eventId, "{\"reason\": \"400 rejected row\", \"attempts\": 1, \"permanent\": true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DEAD_LETTERED"));
        assertEquals("SYNC_FAILED", offerStatusForEvent(eventId));
    }

    @Test
    void unknownEventIs404() throws Exception {
        api.ack(UUID.randomUUID().toString())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("not_found"));
    }

    @Test
    void failureReportRequiresAttempts() throws Exception {
        String eventId = api.publishedEventId(OfferApi.springCashback());
        api.fail(eventId, "{\"reason\": \"x\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors[0].field").value("attempts"));
    }
}
