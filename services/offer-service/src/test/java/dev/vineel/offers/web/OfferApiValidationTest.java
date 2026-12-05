package dev.vineel.offers.web;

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

import java.util.UUID;

import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OfferApiValidationTest {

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

    @Test
    void malformedRequestsReturnFieldErrors() throws Exception {
        String body = """
                {"name": "", "productCode": "CC-CASHBACK", "startDate": "2026-04-01", "endDate": "2026-04-30",
                 "budgetCap": 1000, "terms": {}, "disclaimer": "", "messages": {}, "eligibility": [], "audience": null}
                """;
        api.create(OfferApi.MAKER, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors.length()").value(3))
                .andExpect(jsonPath("$.errors[0].field").value("audience"))
                .andExpect(jsonPath("$.errors[1].field").value("disclaimer"))
                .andExpect(jsonPath("$.errors[2].field").value("name"));
    }

    @Test
    void endDateMustBeAfterStartDate() throws Exception {
        api.create(OfferApi.MAKER, OfferApi.offerJson("Backwards", "CC-CASHBACK", "10", "2026-04-30", "2026-04-01"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("endDate"))
                .andExpect(jsonPath("$.errors[0].message").value("must be after the start date"));
    }

    @Test
    void termsMustStayWithinTheProductSchema() throws Exception {
        api.create(OfferApi.MAKER, OfferApi.offerJson("Too generous", "CC-CASHBACK", "60", "2026-04-01", "2026-04-30"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("terms.introRate"))
                .andExpect(jsonPath("$.errors[0].message").value("must be between 0 and 19.99"));
    }

    @Test
    void channelMessagesAreValidatedPerField() throws Exception {
        String body = OfferApi.springCashback().replace("Reply STOP to opt out.", "Reply to opt out.");
        api.create(OfferApi.MAKER, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.length()").value(1))
                .andExpect(jsonPath("$.errors[0].field").value("messages.SMS.body"))
                .andExpect(jsonPath("$.errors[0].message").value("must include STOP (the opt-out keyword)"));
    }

    @Test
    void termsKeepTheirExactDecimalValue() throws Exception {
        String id = api.createOffer(OfferApi.offerJson("Exact", "CC-CASHBACK", "4.10", "2026-04-01", "2026-04-30"));
        api.fetch(id)
                .andExpect(jsonPath("$.terms.introRate").value(4.10))
                .andExpect(jsonPath("$.terms.creditLimitMax").value(15000))
                .andExpect(jsonPath("$.messages.SMS.body").value("Spring card offer. Reply STOP to opt out."))
                .andExpect(jsonPath("$.audience.priority").value(50));
    }

    @Test
    void overlapEndpointFindsConflictsForTheSameProduct() throws Exception {
        String id = api.createOffer(OfferApi.springCashback());

        mvc.perform(get("/api/v1/offers/overlaps")
                        .param("productCode", "CC-CASHBACK")
                        .param("startDate", "2026-04-15")
                        .param("endDate", "2026-05-15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overlapping").value(true))
                .andExpect(jsonPath("$.conflicts[0].id").value(id))
                .andExpect(jsonPath("$.conflicts[0].name").value("Spring Cashback"));

        mvc.perform(get("/api/v1/offers/overlaps")
                        .param("productCode", "CC-CASHBACK")
                        .param("startDate", "2026-04-15")
                        .param("endDate", "2026-05-15")
                        .param("excludeOfferId", id))
                .andExpect(jsonPath("$.overlapping").value(false));

        mvc.perform(get("/api/v1/offers/overlaps")
                        .param("productCode", "CC-TRAVEL")
                        .param("startDate", "2026-04-15")
                        .param("endDate", "2026-05-15"))
                .andExpect(jsonPath("$.overlapping").value(false));
    }

    @Test
    void overlappingOffersAreRejectedOnSave() throws Exception {
        api.createOffer(OfferApi.springCashback());
        api.create(OfferApi.MAKER, OfferApi.offerJson("Late April", "CC-CASHBACK", "10", "2026-04-20", "2026-05-10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("startDate"));
    }

    @Test
    void mutationsRequireTheUserHeader() throws Exception {
        mvc.perform(post("/api/v1/offers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(OfferApi.springCashback()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void malformedJsonIs400() throws Exception {
        api.create(OfferApi.MAKER, "{").andExpect(status().isBadRequest());
    }

    @Test
    void unknownOfferIs404WithRequestId() throws Exception {
        mvc.perform(get("/api/v1/offers/{id}", UUID.randomUUID()).header("X-Request-Id", "trace-404"))
                .andExpect(status().isNotFound())
                .andExpect(header().string("X-Request-Id", "trace-404"))
                .andExpect(jsonPath("$.code").value("not_found"))
                .andExpect(jsonPath("$.requestId").value("trace-404"));
    }

    @Test
    void requestIdIsGeneratedWhenMissingOrUnsafe() throws Exception {
        mvc.perform(get("/api/v1/products"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Request-Id"));
        mvc.perform(get("/api/v1/products").header("X-Request-Id", "bad id with spaces"))
                .andExpect(header().string("X-Request-Id", not("bad id with spaces")));
    }

    @Test
    void listsProductsAndOffers() throws Exception {
        mvc.perform(get("/api/v1/products"))
                .andExpect(jsonPath("$.length()").value(14))
                .andExpect(jsonPath("$[0].code").value("CC-CASHBACK"))
                .andExpect(jsonPath("$[0].type").value("CREDIT_CARD"))
                .andExpect(jsonPath("$[0].disclaimerPhrases[0]").value("APR"))
                .andExpect(jsonPath("$[0].terms[0].name").value("introRate"))
                .andExpect(jsonPath("$[0].terms[0].max").value(19.99));
        mvc.perform(get("/api/v1/channels"))
                .andExpect(jsonPath("$[0].channel").value("EMAIL"))
                .andExpect(jsonPath("$[0].subjectMax").value(60))
                .andExpect(jsonPath("$[1].requiredText").value("STOP"));

        String id = api.createOffer(OfferApi.springCashback());
        api.update(id, OfferApi.MAKER, null,
                        OfferApi.offerJson("Spring Cashback", "CC-CASHBACK", "0.99", "2026-04-01", "2026-04-30"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/v1/offers"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(id))
                .andExpect(jsonPath("$[0].version").value(2))
                .andExpect(jsonPath("$[0].status").value("DRAFT"));
    }

    @Test
    void offerResponseListsAllowedActions() throws Exception {
        String id = api.createOffer(OfferApi.springCashback());
        api.fetch(id)
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.allowedActions[0]").value("EDIT"))
                .andExpect(jsonPath("$.allowedActions[1]").value("SUBMIT"))
                .andExpect(jsonPath("$.lastEditedBy").value(OfferApi.MAKER))
                .andExpect(jsonPath("$.eligibility[1].values[1]").value("QC"));
    }

    @Test
    void healthEndpointIsUp() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}
