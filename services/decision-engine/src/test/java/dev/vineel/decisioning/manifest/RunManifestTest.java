package dev.vineel.decisioning.manifest;

import dev.vineel.decisioning.TestSupport;
import dev.vineel.decisioning.model.Channel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunManifestTest {

    private static List<String> problems(String json) {
        return assertThrows(ManifestException.class, () -> RunManifest.parse(json)).problems();
    }

    @Test
    void parsesTheGoldenManifest() throws IOException {
        String json = Files.readString(TestSupport.resource("golden/manifest.json"));
        RunManifest m = RunManifest.parse(json);
        assertEquals("golden-run", m.runId());
        assertEquals(LocalDate.of(2026, 4, 1), m.sendDate());
        assertEquals(3, m.offers().size());
        OfferSpec card = m.offers().get(0);
        assertEquals(List.of(Channel.EMAIL, Channel.SMS), card.channels());
        assertEquals(List.of("CC-INFINITE"), card.excludeIfHolds());
        assertEquals(List.of("MTG"), m.offers().get(2).requiresAnyOf());
        assertFalse(m.offers().get(1).ageOfMajority());
        assertEquals(new ChannelPolicy(7, 1, 2), m.contactPolicy().channel(Channel.SMS));
        assertEquals(RunManifest.sha256(json), m.sha256());
    }

    @Test
    void appliesDefaultsForOptionalSettings() {
        RunManifest m = RunManifest.parse("""
                {"runId": "r1", "campaignSalt": "s", "sendDate": "2026-04-01", "offers": [
                  {"offerId": "o1", "version": 1, "contentHash": "%s", "productCode": "HISA", "channels": ["PUSH"],
                   "priority": 1, "valueScore": 0, "audienceCap": 10, "startDate": "2026-04-01", "endDate": "2026-04-01"}]}
                """.formatted("0".repeat(64)));
        assertEquals(2, m.maxOffersPerCustomer());
        assertEquals(ContactPolicy.defaults(), m.contactPolicy());
        OfferSpec o = m.offers().get(0);
        assertEquals(0, o.controlGroupPercent());
        assertEquals(18, o.minimumAge());
        assertTrue(o.ageOfMajority());
        assertEquals(List.of(), o.personalization());
    }

    @Test
    void reportsEveryProblemAtOnce() {
        List<String> problems = problems("""
                {"runId": "bad id!", "campaignSalt": "", "sendDate": "2026-04-31", "offers": [
                  {"offerId": "o1", "version": 0, "contentHash": "x", "productCode": "HISA", "channels": ["FAX"],
                   "priority": 1, "valueScore": 1, "audienceCap": 1, "startDate": "2026-04-01", "endDate": "2026-04-30"}]}
                """);
        assertEquals(List.of(
                "runId: must be 1-64 characters of A-Z, a-z, 0-9 and '-'",
                "campaignSalt: must be 1-100 characters",
                "sendDate: expected an ISO date (yyyy-mm-dd), got \"2026-04-31\"",
                "offers[0].version: must be between 1 and 2147483647"), problems);
    }

    @Test
    void rejectsAnOfferThatIsNotActiveOnTheSendDate() {
        String json = TestSupport.manifest("s", 2, new TestSupport.Offer("o1").window("2026-04-02", "2026-04-30"));
        assertEquals(List.of("offers[0]: offer runs 2026-04-02 to 2026-04-30 and is not active on the send date 2026-04-01"),
                problems(json));
    }

    @Test
    void personalizationIsLimitedToNonSensitiveFields() {
        String json = TestSupport.manifest("s", 2,
                new TestSupport.Offer("o1").personalization("[\"language\", \"creditScoreBand\"]"));
        assertEquals(List.of("offers[0].personalization[1]: \"creditScoreBand\" may not be sent to the delivery platform;"
                + " allowed: [language, province, segment, tenureMonths]"), problems(json));
    }

    @Test
    void rejectsDuplicateOffersAndChannels() {
        assertEquals(List.of("offers[1].offerId: duplicates an earlier offer"),
                problems(TestSupport.manifest("s", 2, new TestSupport.Offer("o1"), new TestSupport.Offer("o1"))));
        assertEquals(List.of("offers[0].channels[1]: duplicate channel EMAIL"),
                problems(TestSupport.manifest("s", 2, new TestSupport.Offer("o1").channels("EMAIL", "EMAIL"))));
        assertEquals(List.of("offers[0].controlGroupPercent: must be between 0 and 50"),
                problems(TestSupport.manifest("s", 2, new TestSupport.Offer("o1").control(51))));
    }

    @Test
    void rejectsInvalidJson() {
        assertTrue(problems("{\"runId\": ").get(0).startsWith("Invalid JSON at line 1"));
    }
}
