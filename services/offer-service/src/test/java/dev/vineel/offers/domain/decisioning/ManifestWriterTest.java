package dev.vineel.offers.domain.decisioning;

import dev.vineel.offers.Fixtures;
import dev.vineel.offers.domain.Audience;
import dev.vineel.offers.domain.ContentHasher;
import dev.vineel.offers.domain.EligibilityRule;
import dev.vineel.offers.domain.Message;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferDraft;
import dev.vineel.offers.domain.OfferVersion;
import dev.vineel.offers.domain.ProductCatalog;
import dev.vineel.offers.domain.RuleType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManifestWriterTest {

    /**
     * The decision engine's contract test parses and runs this exact file, so
     * a change to the manifest format fails here until the engine side has
     * been checked against it too. Tests run from the module directory.
     */
    static final Path CONTRACT = Path.of("../decision-engine/src/test/resources/contract/offer-service-manifest.json");

    static final UUID RUN_ID = UUID.fromString("0f0e0d0c-0b0a-4909-8807-060504030201");
    static final UUID CARD_ID = UUID.fromString("00000000-0000-4000-8000-0000000000c1");
    static final UUID RENEWAL_ID = UUID.fromString("00000000-0000-4000-8000-0000000000c2");
    static final OffsetDateTime T0 = OffsetDateTime.parse("2026-03-01T09:00:00Z");

    static OfferVersion version(UUID id, int version, OfferDraft draft) {
        return new OfferVersion(id, version, draft, ContentHasher.sha256Hex(draft), "alice.analyst", T0);
    }

    static OfferDraft renewal() {
        Map<String, Object> terms = new LinkedHashMap<>();
        terms.put("rateDiscountBps", new BigDecimal("40"));
        terms.put("termYears", new BigDecimal("5"));
        Map<String, Message> messages = new LinkedHashMap<>();
        messages.put("EMAIL", new Message("Renew early and save", "Renew today. %%unsub_center_url%%"));
        messages.put("DIRECT_MAIL", new Message("Your renewal offer", "Details inside."));
        OfferContent content = new OfferContent("Spring renewal", "MTG-RENEWAL", Fixtures.APRIL_1,
                LocalDate.of(2026, 6, 30), new BigDecimal("500000"), terms,
                "Rate discount applies to a 5-year fixed term. The APR may differ from the rate.", messages,
                List.of(new EligibilityRule(RuleType.CREDIT_SCORE_BAND, List.of("FAIR", "GOOD", "VERY_GOOD", "EXCELLENT")),
                        new EligibilityRule(RuleType.HOLDS_NONE, List.of("PL-LOAN")),
                        new EligibilityRule(RuleType.MAX_AGE, List.of("75"))));
        return new OfferDraft(content, new Audience("ALL", List.of("EMAIL", "DIRECT_MAIL"), 0, 90, new BigDecimal("300"), 2));
    }

    static String contractManifest() {
        ProductCatalog catalog = ProductCatalog.defaultCatalog();
        return ManifestWriter.write(RUN_ID, LocalDate.of(2026, 4, 1), "contract-test", ContactPolicy.defaults(), List.of(
                new ManifestWriter.ManifestOffer(version(RENEWAL_ID, 2, renewal()), catalog.find("MTG-RENEWAL").orElseThrow()),
                new ManifestWriter.ManifestOffer(version(CARD_ID, 1, Fixtures.draft()), catalog.find("CC-CASHBACK").orElseThrow())));
    }

    @Test
    void theManifestMatchesTheContractTheEngineIsTestedAgainst() throws Exception {
        String expected = Files.readString(CONTRACT, StandardCharsets.UTF_8).strip();
        assertEquals(expected, contractManifest(),
                "offer-service now writes a different manifest; update " + CONTRACT + " and run the engine's contract test");
    }

    @Test
    void offersAreSortedAndResolvedAgainstTheCatalog() {
        String manifest = contractManifest();
        assertTrue(manifest.indexOf(CARD_ID.toString()) < manifest.indexOf(RENEWAL_ID.toString()));
        assertTrue(manifest.contains("\"holding\":{\"excludeIfHolds\":[],\"requiresAnyOf\":[\"MTG\"]}"));
        assertTrue(manifest.contains("\"channels\":[\"EMAIL\",\"DIRECT_MAIL\"]"), "channels in preference order");
        assertTrue(manifest.contains("\"ageOfMajority\":true"));
        assertTrue(manifest.contains("\"personalization\":[\"language\",\"province\"]"));
        assertTrue(manifest.contains("\"maxOffersPerCustomer\":2"));
        assertTrue(manifest.contains("\"SMS\":{\"max30d\":2,\"max7d\":1,\"minDaysBetween\":7}"));
    }

    @Test
    void rulesAreTranslatedIntoEngineClauses() {
        List<Map<String, Object>> card = ManifestWriter.clauses(Fixtures.draft().content(), Fixtures.draft().audience());
        assertEquals(List.of(
                Map.of("attribute", "segment", "op", "in", "values", List.of("MASS_RETAIL")),
                Map.of("attribute", "age", "op", "gte", "value", 18),
                Map.of("attribute", "province", "op", "in", "values", List.of("ON", "QC"))), card);
        List<Map<String, Object>> renewal = ManifestWriter.clauses(renewal().content(), renewal().audience());
        assertEquals(List.of(
                Map.of("attribute", "creditScoreBand", "op", "in", "values", List.of("EXCELLENT", "FAIR", "GOOD", "VERY_GOOD")),
                Map.of("attribute", "productsHeld", "op", "holdsNone", "values", List.of("PL-LOAN")),
                Map.of("attribute", "age", "op", "lte", "value", 75)), renewal);
    }

    @Test
    void theSameInputsGiveTheSameBytes() {
        assertEquals(contractManifest(), contractManifest());
    }
}
