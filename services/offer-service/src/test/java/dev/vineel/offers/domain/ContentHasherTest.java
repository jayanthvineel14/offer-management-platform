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
        String expectedJson = "{\"audience\":{\"channels\":[\"EMAIL\",\"SMS\"],\"controlGroupPercent\":10,\"segmentCode\":\"MASS_RETAIL\"},"
                + "\"content\":{\"budgetCap\":250000,\"discountPercent\":15,\"eligibility\":["
                + "{\"type\":\"MIN_AGE\",\"values\":[\"18\"]},{\"type\":\"PROVINCE\",\"values\":[\"ON\",\"QC\"]}],"
                + "\"endDate\":\"2026-04-30\",\"name\":\"Spring Cashback\",\"productCode\":\"CC-CASHBACK\",\"startDate\":\"2026-04-01\"}}";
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
    void ignoresDecimalScale() {
        OfferDraft base = Fixtures.draft();
        assertEquals(ContentHasher.sha256Hex(base), ContentHasher.sha256Hex(Fixtures.withDiscount(base, "15.00")));
    }

    @Test
    void changesWhenTermsChange() {
        OfferDraft base = Fixtures.draft();
        assertNotEquals(ContentHasher.sha256Hex(base), ContentHasher.sha256Hex(Fixtures.withDiscount(base, "15.01")));
    }

    @Test
    void changesWhenTheAudienceChanges() {
        OfferDraft base = Fixtures.draft();
        OfferDraft widened = Fixtures.withAudience(base, new Audience("MASS_RETAIL", List.of("EMAIL", "SMS", "PUSH"), 10));
        OfferDraft smallerControl = Fixtures.withAudience(base, new Audience("MASS_RETAIL", List.of("EMAIL", "SMS"), 5));
        String hash = ContentHasher.sha256Hex(base);
        assertNotEquals(hash, ContentHasher.sha256Hex(widened));
        assertNotEquals(hash, ContentHasher.sha256Hex(smallerControl));
    }

    @Test
    void isLowercaseHex() {
        assertTrue(ContentHasher.sha256Hex(Fixtures.draft()).matches("[0-9a-f]{64}"));
    }
}
