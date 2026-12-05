package dev.vineel.offers.domain;

import dev.vineel.offers.Fixtures;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OfferValidatorTest {

    private final OfferValidator validator = new OfferValidator(ProductCatalog.defaultCatalog());

    private List<String> fields(OfferDraft draft) {
        return validator.validate(draft).stream().map(Violation::field).toList();
    }

    private List<String> problems(OfferDraft draft) {
        return validator.validate(draft).stream().map(v -> v.field() + ": " + v.message()).toList();
    }

    private static Map<String, Object> terms(Object... pairs) {
        Map<String, Object> terms = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            Object value = pairs[i + 1];
            terms.put((String) pairs[i], value instanceof String s && s.matches("-?[0-9.]+") ? new BigDecimal(s) : value);
        }
        return terms;
    }

    @Test
    void acceptsAValidOffer() {
        assertEquals(List.of(), validator.validate(Fixtures.draft()));
    }

    @Test
    void everyProductInTheCatalogHasAConsistentSchema() {
        ProductCatalog catalog = ProductCatalog.defaultCatalog();
        assertEquals(14, catalog.all().size());
        for (Product p : catalog.all()) {
            for (TermConstraint c : p.constraints()) {
                assertTrue(p.term(c.field()).isPresent() && p.term(c.other()).isPresent(), p.code() + " " + c);
            }
            assertTrue(p.terms().stream().anyMatch(TermField::required), p.code() + " has no required term");
        }
    }

    @Test
    void endDateMustBeAfterStartDate() {
        OfferDraft sameDay = Fixtures.withDates(Fixtures.draft(), Fixtures.APRIL_1, Fixtures.APRIL_1);
        assertEquals(List.of("endDate: must be after the start date"), problems(sameDay));
        assertEquals(List.of("endDate"), fields(Fixtures.withDates(Fixtures.draft(), Fixtures.APRIL_30, Fixtures.APRIL_1)));
    }

    @Test
    void termsAreCheckedAgainstTheProductSchema() {
        assertEquals(List.of(), fields(Fixtures.withIntroRate(Fixtures.draft(), "19.99")));
        assertEquals(List.of("terms.introRate: must be between 0 and 19.99"),
                problems(Fixtures.withIntroRate(Fixtures.draft(), "20")));
        assertEquals(List.of("terms.introRate: must have at most 2 decimal places"),
                problems(Fixtures.withIntroRate(Fixtures.draft(), "1.999")));

        OfferDraft card = Fixtures.withTerms(Fixtures.draft(), terms(
                "creditLimitMin", "20000", "creditLimitMax", "15000", "introRateMonths", "6.5",
                "welcomeBonusPoints", "1000", "introRate", "fast"));
        assertEquals(List.of(
                "terms.creditLimitMin: must be between 500 and 15000",
                "terms.introRate: must be a number",
                "terms.introRateMonths: must be a whole number",
                "terms.welcomeBonusPoints: is not a term of CC-CASHBACK"), problems(card));
    }

    @Test
    void termBoundsDependOnTheCardTier() {
        Map<String, Object> premium = terms("creditLimitMin", "1000", "creditLimitMax", "60000", "welcomeBonusPoints", "50000");
        assertEquals(List.of(
                "terms.creditLimitMax: must be between 5000 and 50000",
                "terms.creditLimitMin: must be between 5000 and 50000"),
                problems(Fixtures.withProduct(Fixtures.draft(), "CC-TRAVEL", premium, Fixtures.CARD_DISCLAIMER)));
        Map<String, Object> prestige = terms("creditLimitMin", "10000", "creditLimitMax", "60000", "welcomeBonusPoints", "100000",
                "annualFeeWaiverMonths", "12");
        assertEquals(List.of(), problems(Fixtures.withProduct(Fixtures.draft(), "CC-INFINITE", prestige, Fixtures.CARD_DISCLAIMER)));
    }

    @Test
    void crossFieldRulesBetweenTerms() {
        assertEquals(List.of("terms.creditLimitMax: must be at least minimum credit limit (12000)"),
                problems(Fixtures.withTerms(Fixtures.draft(), terms("creditLimitMin", "12000", "creditLimitMax", "9000"))));
        assertEquals(List.of("terms.introRateMonths: is required when introductory purchase rate is set"),
                problems(Fixtures.withTerms(Fixtures.draft(), terms("creditLimitMin", "500", "creditLimitMax", "900",
                        "introRate", "0"))));
    }

    @Test
    void choicesBooleansAndAllowedValues() {
        Map<String, Object> gic = terms("bonusRate", "0.25", "termMonths", "13", "minimumDeposit", "1000");
        assertEquals(List.of("terms.termMonths: must be one of 6, 12, 18, 24, 36, 48, 60"),
                problems(Fixtures.withProduct(Fixtures.draft(), "GIC-TERM", gic, "Bonus rate applies to new deposits. CDIC eligible.")));
        gic.put("termMonths", new BigDecimal("18.0"));
        assertEquals(List.of(), problems(Fixtures.withProduct(Fixtures.draft(), "GIC-TERM", gic,
                "Bonus rate applies to new deposits. CDIC eligible.")));

        Map<String, Object> chequing = terms("feeWaiverMonths", "6", "directDepositRequired", "yes");
        assertEquals(List.of("terms.directDepositRequired: must be true or false"),
                problems(Fixtures.withProduct(Fixtures.draft(), "CHQ-PLUS", chequing, "Deposits are eligible for CDIC coverage.")));

        Map<String, Object> insurance = terms("freeMonths", "3", "coverage", "LIFE_ONLY");
        assertEquals(List.of("terms.coverage: must be one of LIFE, LIFE_AND_DISABILITY, CRITICAL_ILLNESS"),
                problems(Fixtures.withProduct(Fixtures.draft(), "INS-CREDITOR", insurance,
                        "Creditor insurance is optional and can be cancelled at any time.")));
    }

    @Test
    void requiredTermsAndDisclaimerWording() {
        OfferDraft mortgage = Fixtures.withProduct(Fixtures.draft(), "MTG-RENEWAL", terms("cashbackPercent", "1"),
                "Renew early and save on your rate. Conditions apply.");
        assertEquals(List.of(
                "disclaimer: must mention \"APR\" for mortgage offers",
                "terms.rateDiscountBps: is required",
                "terms.termYears: is required"), problems(mortgage));

        OfferDraft insurance = Fixtures.withProduct(Fixtures.draft(), "INS-CREDITOR",
                terms("freeMonths", "3", "coverage", "LIFE"), "Protect your loan payments today.");
        assertEquals(List.of("disclaimer: must mention \"optional\" for creditor insurance offers"), problems(insurance));
        assertEquals(List.of("disclaimer: must be 20 to 1500 characters"),
                problems(Fixtures.withProduct(Fixtures.draft(), "CC-CASHBACK", Fixtures.cardTerms("1"), "APR applies.")));
        assertEquals(List.of("disclaimer: is required"),
                problems(Fixtures.withProduct(Fixtures.draft(), "CC-CASHBACK", Fixtures.cardTerms("1"), "  ")));
    }

    @Test
    void messagesFollowEachChannelsLimits() {
        Map<String, Message> messages = new HashMap<>();
        messages.put("EMAIL", new Message("x".repeat(61), "No unsubscribe link here"));
        messages.put("SMS", new Message("Subject", "y".repeat(161)));
        messages.put("PUSH", new Message("Title", "Body"));
        assertEquals(List.of(
                "messages.EMAIL.body: must include %%unsub_center_url%% (the unsubscribe link)",
                "messages.EMAIL.subject: must be at most 60 characters (has 61)",
                "messages.PUSH: is not a channel of this offer's audience",
                "messages.SMS.body: must be at most 160 characters (has 161)",
                "messages.SMS.body: must include STOP (the opt-out keyword)",
                "messages.SMS.subject: is not used for SMS"), problems(Fixtures.withMessages(Fixtures.draft(), messages)));

        Map<String, Message> missing = new HashMap<>();
        missing.put("EMAIL", new Message(" ", "%%unsub_center_url%%"));
        assertEquals(List.of(
                "messages.EMAIL.subject: is required",
                "messages.SMS: is required for the SMS channel"), problems(Fixtures.withMessages(Fixtures.draft(), missing)));
    }

    @Test
    void productMustExist() {
        OfferDraft unknown = Fixtures.draft("Offer", "CC-UNKNOWN", "1", Fixtures.APRIL_1, Fixtures.APRIL_30);
        assertEquals(List.of("productCode"), fields(unknown));
    }

    @Test
    void checksEligibilityRules() {
        OfferDraft draft = Fixtures.withRules(Fixtures.draft(), List.of(
                new EligibilityRule(RuleType.MIN_AGE, List.of("16")),
                new EligibilityRule(RuleType.PROVINCE, List.of("ON", "XX")),
                new EligibilityRule(RuleType.MIN_AGE, List.of("21")),
                new EligibilityRule(RuleType.SEGMENT, List.of()),
                new EligibilityRule(RuleType.MIN_TENURE_MONTHS, List.of("6", "12")),
                new EligibilityRule(RuleType.CREDIT_SCORE_BAND, List.of("GOOD", "GREAT")),
                new EligibilityRule(RuleType.HOLDS_NONE, List.of("CC-TRAVEL", "BOAT")),
                new EligibilityRule(RuleType.LANGUAGE, List.of("DE")),
                new EligibilityRule(RuleType.INCOME_BAND, List.of("60K_100K")),
                new EligibilityRule(RuleType.HOLDS_ANY, List.of("MTG"))));
        assertEquals(List.of(
                "eligibility[0].values: must be between 18 and 120",
                "eligibility[1].values: XX is not a Canadian province or territory code",
                "eligibility[2].type: duplicates an earlier MIN_AGE rule",
                "eligibility[3].values: must contain at least one value",
                "eligibility[4].values: must contain exactly one value",
                "eligibility[5].values: GREAT is not a credit score band; use one of POOR, FAIR, GOOD, VERY_GOOD, EXCELLENT",
                "eligibility[6].values: BOAT is not a known product",
                "eligibility[7].values: DE is not a supported language (EN, FR)"), problems(draft));
    }

    @Test
    void ruleValuesMustBeNumbersWhereExpected() {
        OfferDraft draft = Fixtures.withRules(Fixtures.draft(), List.of(
                new EligibilityRule(RuleType.MIN_TENURE_MONTHS, List.of("twelve"))));
        assertEquals(List.of("eligibility[0].values: must be a whole number"), problems(draft));
    }

    @Test
    void checksTheAudience() {
        Audience bad = new Audience("mass retail", List.of("FAX"), 60, 101, new BigDecimal("1.234"), 0);
        assertEquals(List.of("audience.audienceCap", "audience.channels", "audience.controlGroupPercent",
                        "audience.priority", "audience.segmentCode", "audience.valueScore"),
                fields(Fixtures.withMessages(Fixtures.withAudience(Fixtures.draft(), bad), Map.of())));
        assertEquals(List.of("audience"),
                fields(Fixtures.withMessages(Fixtures.withAudience(Fixtures.draft(), null), Map.of())));
        assertEquals(List.of("audience.channels"), fields(Fixtures.withMessages(
                Fixtures.withAudience(Fixtures.draft(), Fixtures.audience(List.of(), 0)), Map.of())));
    }

    @Test
    void reportsMissingFields() {
        OfferContent empty = new OfferContent(" ", null, null, null, null, null, null, null, null);
        assertEquals(List.of("budgetCap", "endDate", "messages.EMAIL", "messages.SMS", "name", "productCode", "startDate"),
                fields(Fixtures.withContent(Fixtures.draft(), empty)));
    }
}
