package dev.vineel.offers.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Small HTTP helper shared by the API tests. */
final class OfferApi {

    static final String MAKER = "alice.analyst";
    static final String CHECKER = "bob.approver";

    private final MockMvc mvc;
    private final ObjectMapper json;

    OfferApi(MockMvc mvc, ObjectMapper json) {
        this.mvc = mvc;
        this.json = json;
    }

    static void clean(JdbcClient jdbc) {
        jdbc.sql("DELETE FROM decision_run_audiences").update();
        jdbc.sql("DELETE FROM decision_run_offers").update();
        jdbc.sql("DELETE FROM decision_runs").update();
        jdbc.sql("DELETE FROM response_events").update();
        jdbc.sql("DELETE FROM consent_revocations").update();
        jdbc.sql("DELETE FROM outbox").update();
        jdbc.sql("DELETE FROM approvals").update();
        jdbc.sql("DELETE FROM offer_versions").update();
        jdbc.sql("DELETE FROM offers").update();
    }

    /** A credit card offer whose terms are valid for every card in the default catalog. */
    static String offerJson(String name, String productCode, String introRate, String start, String end) {
        return """
                {"name": "%s", "productCode": "%s", "startDate": "%s", "endDate": "%s", "budgetCap": 250000,
                 "terms": {"introRate": %s, "introRateMonths": 6, "creditLimitMin": 5000, "creditLimitMax": 15000},
                 "disclaimer": "The introductory rate applies to purchases for 6 months, then the standard purchase APR applies.",
                 "messages": {
                   "EMAIL": {"subject": "Spring card offer", "body": "Apply today. Unsubscribe: %%%%unsub_center_url%%%%"},
                   "SMS": {"body": "Spring card offer. Reply STOP to opt out."}},
                 "eligibility": [{"type": "MIN_AGE", "values": ["18"]}, {"type": "PROVINCE", "values": ["ON", "QC"]}],
                 "audience": {"segmentCode": "MASS_RETAIL", "channels": ["EMAIL", "SMS"], "controlGroupPercent": 10,
                              "priority": 50, "valueScore": 120, "audienceCap": 250000}}
                """.formatted(name, productCode, start, end, introRate);
    }

    static String springCashback() {
        return offerJson("Spring Cashback", "CC-CASHBACK", "1.99", "2026-04-01", "2026-04-30");
    }

    ResultActions create(String user, String body) throws Exception {
        return mvc.perform(withUser(post("/api/v1/offers"), user)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    ResultActions update(String id, String user, String ifMatch, String body) throws Exception {
        MockHttpServletRequestBuilder request = withUser(put("/api/v1/offers/{id}", id), user)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return mvc.perform(request);
    }

    ResultActions submit(String id, String user) throws Exception {
        return mvc.perform(withUser(post("/api/v1/offers/{id}/submit", id), user));
    }

    ResultActions approve(String id, String user) throws Exception {
        return mvc.perform(withUser(post("/api/v1/offers/{id}/approve", id), user));
    }

    ResultActions publish(String id, String user, String ifMatch) throws Exception {
        MockHttpServletRequestBuilder request = withUser(post("/api/v1/offers/{id}/publish", id), user);
        if (ifMatch != null) {
            request.header("If-Match", ifMatch);
        }
        return mvc.perform(request);
    }

    ResultActions fetch(String id) throws Exception {
        return mvc.perform(get("/api/v1/offers/{id}", id));
    }

    ResultActions ack(String eventId) throws Exception {
        return mvc.perform(post("/internal/outbox/{eventId}/ack", eventId));
    }

    ResultActions fail(String eventId, String body) throws Exception {
        return mvc.perform(post("/internal/outbox/{eventId}/fail", eventId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    ResultActions pending(int limit) throws Exception {
        return mvc.perform(get("/internal/outbox").param("limit", String.valueOf(limit)));
    }

    String createOffer(String body) throws Exception {
        return read(create(MAKER, body).andExpect(status().isCreated())).get("id").asText();
    }

    /** Creates an offer as the maker and takes it through submission and approval by the checker. */
    String approvedOffer(String body) throws Exception {
        String id = createOffer(body);
        submit(id, MAKER).andExpect(status().isOk());
        approve(id, CHECKER).andExpect(status().isOk());
        return id;
    }

    String approvedOffer() throws Exception {
        return approvedOffer(springCashback());
    }

    /** Publishes version 1 of a fresh approved offer and returns the outbox event id. */
    String publishedEventId(String body) throws Exception {
        String id = approvedOffer(body);
        return read(publish(id, MAKER, "\"1\"").andExpect(status().isAccepted())).get("eventId").asText();
    }

    /** Creates, approves and publishes an offer, then acknowledges the publish event so the offer is LIVE. */
    String liveOffer(String body) throws Exception {
        String id = approvedOffer(body);
        String eventId = read(publish(id, MAKER, "\"1\"").andExpect(status().isAccepted())).get("eventId").asText();
        ack(eventId).andExpect(status().isOk());
        return id;
    }

    JsonNode read(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private static MockHttpServletRequestBuilder withUser(MockHttpServletRequestBuilder request, String user) {
        return request.header("X-User", user);
    }
}
