package dev.vineel.offers.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Decision runs through the HTTP API, with the engine and sync-worker played by the test. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DecisionRunApiTest {

    private static final String SHA = "ab".repeat(32);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcClient jdbc;

    private OfferApi api;
    private final LocalDate today = LocalDate.now(ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        OfferApi.clean(jdbc);
        api = new OfferApi(mvc, json);
    }

    private String liveCard() throws Exception {
        return api.liveOffer(OfferApi.offerJson("Run card", "CC-CASHBACK", "1.99", today.toString(), today.plusDays(30).toString()));
    }

    private ResultActions requestRun(String offerId, LocalDate sendDate) throws Exception {
        return mvc.perform(post("/api/v1/decision-runs")
                .header("X-User", OfferApi.MAKER)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"offerIds\": [\"" + offerId + "\"], \"sendDate\": \"" + sendDate + "\", \"campaignSalt\": \"api-test\"}"));
    }

    private String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString();
    }

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /** What the engine posts back: rows per channel for the run's one offer. */
    private String summary(String runId, String manifestSha, String offerId, String hash, long email, long sms) {
        return """
                {"formatVersion": 1, "runId": "%s", "manifestSha256": "%s",
                 "offers": [{"offerId": "%s", "version": 1, "contentHash": "%s", "audience": %d, "stages": []}],
                 "files": {"audiences": [
                   {"offerId": "%s", "channel": "EMAIL", "file": "audience-%s-EMAIL.csv", "rows": %d, "sha256": "%s"},
                   {"offerId": "%s", "channel": "SMS", "file": "audience-%s-SMS.csv", "rows": %d, "sha256": "%s"}],
                   "controlGroup": {"file": "control-group.csv", "rows": 40, "sha256": "%s"}}}
                """.formatted(runId, manifestSha, offerId, hash, Math.max(email, sms), offerId, offerId, email, SHA,
                offerId, offerId, sms, SHA, SHA);
    }

    /** Requests a run, claims it like the engine and posts a result; returns the run id. */
    private String decidedRun(String offerId, long email, long sms) throws Exception {
        JsonNode run = api.read(requestRun(offerId, today.plusDays(1)).andExpect(status().isCreated()));
        String runId = run.get("id").asText();
        mvc.perform(post("/internal/decision-runs/claim")).andExpect(status().isOk()).andExpect(jsonPath("$.runId").value(runId));
        String manifest = body(mvc.perform(get("/internal/decision-runs/{id}/manifest", runId)).andExpect(status().isOk()));
        assertEquals(run.get("manifestSha256").asText(), sha256(manifest));
        String hash = run.get("offers").get(0).get("contentHash").asText();
        assertTrue(manifest.contains("\"contentHash\":\"" + hash + "\""));
        mvc.perform(post("/internal/decision-runs/{id}/result", runId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(summary(runId, sha256(manifest), offerId, hash, email, sms)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AWAITING_APPROVAL"))
                .andExpect(jsonPath("$.summary.formatVersion").value(1));
        return runId;
    }

    @Test
    void aRunGoesFromRequestToDelivered() throws Exception {
        String offerId = liveCard();
        String runId = decidedRun(offerId, 1_200, 0);
        mvc.perform(post("/internal/decision-runs/claim")).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/decision-runs/{id}", runId))
                .andExpect(jsonPath("$.allowedActions[0]").value("APPROVE_DELIVERY"))
                .andExpect(jsonPath("$.audiences[0].channel").value("EMAIL"))
                .andExpect(jsonPath("$.audiences[0].rowCount").value(1200))
                .andExpect(jsonPath("$.offers[0].name").value("Run card"));

        mvc.perform(post("/api/v1/decision-runs/{id}/approve-delivery", runId).header("X-User", OfferApi.CHECKER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERING"))
                .andExpect(jsonPath("$.audiences[1].status").value("SKIPPED"));

        JsonNode pending = api.read(api.pending(10)
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].eventType").value("audience.delivery"))
                .andExpect(jsonPath("$[0].payload.expectedRows").value(1202))
                .andExpect(jsonPath("$[0].payload.file").value(runId + "/audience-" + offerId + "-EMAIL.csv")));
        String eventId = pending.get(0).get("eventId").asText();

        mvc.perform(post("/internal/outbox/{eventId}/ack", eventId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"acceptedRows\": 1202}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"));
        mvc.perform(get("/api/v1/decision-runs/{id}", runId))
                .andExpect(jsonPath("$.status").value("DELIVERED"))
                .andExpect(jsonPath("$.audiences[0].status").value("DELIVERED"))
                .andExpect(jsonPath("$.audiences[0].acceptedRows").value(1202));
        mvc.perform(get("/api/v1/decision-runs"))
                .andExpect(jsonPath("$[0].id").value(runId))
                .andExpect(jsonPath("$[0].status").value("DELIVERED"));
    }

    @Test
    void anOfferEditedWhileTheRunWaitsIsRejectedAtApproval() throws Exception {
        String offerId = liveCard();
        String runId = decidedRun(offerId, 500, 300);
        api.update(offerId, OfferApi.MAKER, null,
                        OfferApi.offerJson("Run card", "CC-CASHBACK", "2.49", today.toString(), today.plusDays(30).toString()))
                .andExpect(status().isOk());

        mvc.perform(post("/api/v1/decision-runs/{id}/approve-delivery", runId).header("X-User", OfferApi.CHECKER))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("guardrail_failed"));
        mvc.perform(get("/api/v1/decision-runs/{id}", runId))
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.allowedActions.length()").value(0));
        api.pending(10).andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void aMismatchedResultIsRefusedAndTheEngineCanReportFailure() throws Exception {
        String offerId = liveCard();
        String runId = api.read(requestRun(offerId, today.plusDays(1))).get("id").asText();
        mvc.perform(post("/internal/decision-runs/claim")).andExpect(status().isOk());
        mvc.perform(post("/internal/decision-runs/{id}/result", runId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(summary(runId, "0".repeat(64), offerId, SHA, 1, 1)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("manifest_mismatch"));
        mvc.perform(post("/internal/decision-runs/{id}/result", runId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"runId\": \"" + runId + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("summary"));
        mvc.perform(post("/internal/decision-runs/{id}/fail", runId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\": \"snapshot control file is missing\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureReason").value("snapshot control file is missing"));
    }

    @Test
    void runsAreValidatedOnRequest() throws Exception {
        String offerId = liveCard();
        requestRun(offerId, today.minusDays(1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("sendDate"));
        requestRun(offerId, today.plusDays(45))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("offerIds[0]"));
    }

    @Test
    void responsesFeedTheNextRunsContactHistory() throws Exception {
        String offerId = liveCard();
        String sent = OffsetDateTime.now(ZoneOffset.UTC).minusDays(1).toString();
        String batch = """
                {"events": [
                  {"eventId": "mc-1", "customerKey": "0123456789abcdef0123456789abcdef", "channel": "EMAIL", "type": "SENT",
                   "occurredAt": "%s", "offerId": "%s"},
                  {"eventId": "mc-2", "customerKey": "0123456789abcdef0123456789abcdef", "channel": "SMS",
                   "type": "UNSUBSCRIBED", "occurredAt": "%s"}]}
                """.formatted(sent, offerId, sent);
        mvc.perform(post("/internal/responses").contentType(MediaType.APPLICATION_JSON).content(batch))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(2))
                .andExpect(jsonPath("$.duplicates").value(0));
        mvc.perform(post("/internal/responses").contentType(MediaType.APPLICATION_JSON).content(batch))
                .andExpect(jsonPath("$.accepted").value(0))
                .andExpect(jsonPath("$.duplicates").value(2));

        String runId = api.read(requestRun(offerId, today.plusDays(1))).get("id").asText();
        String history = body(mvc.perform(get("/internal/decision-runs/{id}/history", runId)).andExpect(status().isOk()));
        String day = today.minusDays(1).toString();
        assertEquals("customer_key,channel,event_type,event_date,product_code\n"
                + "0123456789abcdef0123456789abcdef,EMAIL,SENT," + day + ",CC-CASHBACK\n"
                + "0123456789abcdef0123456789abcdef,SMS,UNSUBSCRIBED," + day + ",\n", history);

        mvc.perform(post("/internal/responses").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"events\": [{\"eventId\": \"x\", \"customerKey\": \"k\", \"channel\": \"FAX\", \"type\": \"SENT\","
                                + " \"occurredAt\": \"" + sent + "\", \"offerId\": \"" + offerId + "\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("events[0].channel"));
    }
}
