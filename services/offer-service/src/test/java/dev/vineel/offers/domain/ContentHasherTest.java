package dev.vineel.offers.domain;

import dev.vineel.offers.Fixtures;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContentHasherTest {

    @Test
    void hashesTheExpectedCanonicalDocument() throws Exception {
        String expectedJson = "{\"audience\":{\"audienceCap\":250000,\"channels\":[\"EMAIL\",\"SMS\"],\"controlGroupPercent\":10,"
                + "\"priority\":50,\"segmentCode\":\"MASS_RETAIL\",\"valueScore\":120},"
                + "\"content\":{\"budgetCap\":250000,\"disclaimer\":\"" + Fixtures.CARD_DISCLAIMER + "\",\"eligibility\":["
                + "{\"type\":\"MIN_AGE\",\"values\":[\"18\"]},{\"type\":\"PROVINCE\",\"values\":[\"ON\",\"QC\"]}],"
                + "\"endDate\":\"2026-04-30\","
                + "\"messages\":{\"EMAIL\":{\"body\":\"Your new card is one tap away. Unsubscribe: %%unsub_center_url%%\","
                + "\"subject\":\"1.99% on purchases for six months\"},"
                + "\"SMS\":{\"body\":\"1.99% on card purchases for 6 months. Reply STOP to opt out.\",\"subject\":null}},"
                + "\"name\":\"Spring Cashback\",\"productCode\":\"CC-CASHBACK\",\"startDate\":\"2026-04-01\","
                + "\"terms\":{\"creditLimitMax\":15000,\"creditLimitMin\":5000,\"introRate\":1.99,\"introRateMonths\":6}}}";
        assertEquals(expectedJson, CanonicalJson.write(ContentHasher.canonicalForm(Fixtures.draft())));

        String expectedHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(expectedJson.getBytes(StandardCharsets.UTF_8)));
        assertEquals(expectedHash, ContentHasher.sha256Hex(Fixtures.draft()));
        assertEquals(64, expectedHash.length());
    }

    @Test
    void ignoresRuleOrderValueOrderAndCase() {
        OfferDraft base = Fixtures.draft();
        OfferDraft reordered = Fixtures.withRules(base, List.of(
                new EligibilityRule(RuleType.PROVINCE, List.of("qc", " ON ")),
                new EligibilityRule(RuleType.MIN_AGE, List.of("18"))));
        assertEquals(ContentHasher.sha256Hex(base), ContentHasher.sha256Hex(reordered));
    }

    @Test
    void ignoresDecimalScaleAndHowNumbersWereParsed() {
        OfferDraft base = Fixtures.draft();
        assertEquals(ContentHasher.sha256Hex(base), ContentHasher.sha256Hex(Fixtures.withIntroRate(base, "1.990")));
        java.util.Map<String, Object> asParsedByJackson = new java.util.HashMap<>();
        asParsedByJackson.put("introRate", 1.99d);
        asParsedByJackson.put("introRateMonths", 6);
        asParsedByJackson.put("creditLimitMin", 5000L);
        asParsedByJackson.put("creditLimitMax", 15000);
        assertEquals(ContentHasher.sha256Hex(base), ContentHasher.sha256Hex(Fixtures.withTerms(base, asParsedByJackson)));
    }

    @Test
    void changesWhenTermsChange() {
        OfferDraft base = Fixtures.draft();
        assertNotEquals(ContentHasher.sha256Hex(base), ContentHasher.sha256Hex(Fixtures.withIntroRate(base, "1.98")));
    }

    @Test
    void changesWhenAMessageOrTheDisclaimerChanges() {
        OfferDraft base = Fixtures.draft();
        java.util.Map<String, Message> messages = new java.util.HashMap<>(base.content().messages());
        messages.put("EMAIL", new Message("A different subject", messages.get("EMAIL").body()));
        assertNotEquals(ContentHasher.sha256Hex(base), ContentHasher.sha256Hex(Fixtures.withMessages(base, messages)));
        OfferDraft reworded = Fixtures.withProduct(base, "CC-CASHBACK", base.content().terms(),
                Fixtures.CARD_DISCLAIMER + " Conditions apply.");
        assertNotEquals(ContentHasher.sha256Hex(base), ContentHasher.sha256Hex(reworded));
    }

    @Test
    void changesWhenTheAudienceChanges() {
        OfferDraft base = Fixtures.draft();
        OfferDraft widened = Fixtures.withAudience(base, Fixtures.audience(List.of("EMAIL", "SMS", "PUSH"), 10));
        OfferDraft smallerControl = Fixtures.withAudience(base, Fixtures.audience(List.of("EMAIL", "SMS"), 5));
        OfferDraft higherPriority = Fixtures.withAudience(base, new Audience("MASS_RETAIL", List.of("EMAIL", "SMS"), 10,
                60, new java.math.BigDecimal("120"), 250_000));
        String hash = ContentHasher.sha256Hex(base);
        assertNotEquals(hash, ContentHasher.sha256Hex(widened));
        assertNotEquals(hash, ContentHasher.sha256Hex(smallerControl));
        assertNotEquals(hash, ContentHasher.sha256Hex(higherPriority));
    }

    @Test
    void isLowercaseHex() {
        assertTrue(ContentHasher.sha256Hex(Fixtures.draft()).matches("[0-9a-f]{64}"));
    }
}
