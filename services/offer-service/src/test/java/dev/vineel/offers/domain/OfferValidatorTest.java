package dev.vineel.offers.domain;

import dev.vineel.offers.Fixtures;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OfferValidatorTest {

    private final OfferValidator validator = new OfferValidator(ProductCatalog.defaultCatalog());

    private List<String> fields(OfferDraft draft) {
        return validator.validate(draft).stream().map(Violation::field).toList();
    }

    @Test
    void acceptsAValidOffer() {
        assertEquals(List.of(), validator.validate(Fixtures.draft()));
    }

    @Test
    void endDateMustBeAfterStartDate() {
        OfferDraft sameDay = Fixtures.withDates(Fixtures.draft(), Fixtures.APRIL_1, Fixtures.APRIL_1);
        List<Violation> violations = validator.validate(sameDay);
        assertEquals(1, violations.size());
        assertEquals("endDate", violations.get(0).field());
        assertEquals("must be after the start date", violations.get(0).message());

        OfferDraft inverted = Fixtures.withDates(Fixtures.draft(), Fixtures.APRIL_30, Fixtures.APRIL_1);
        assertEquals(List.of("endDate"), fields(inverted));
    }

    @Test
    void discountMustStayWithinTheProductCap() {
        assertEquals(List.of(), fields(Fixtures.withDiscount(Fixtures.draft(), "50")));
        List<Violation> violations = validator.validate(Fixtures.withDiscount(Fixtures.draft(), "50.01"));
        assertEquals(List.of("discountPercent"), violations.stream().map(Violation::field).toList());
        assertTrue(violations.get(0).message().contains("50% cap for CC-CASHBACK"));
        assertEquals(List.of("discountPercent"), fields(Fixtures.withDiscount(Fixtures.draft(), "0")));
    }

    @Test
    void productMustExist() {
        OfferDraft unknown = Fixtures.draft("Offer", "CC-UNKNOWN", "10", Fixtures.APRIL_1, Fixtures.APRIL_30);
        assertEquals(List.of("productCode"), fields(unknown));
    }

    @Test
    void checksEligibilityRules() {
        OfferDraft draft = Fixtures.withRules(Fixtures.draft(), List.of(
                new EligibilityRule(RuleType.MIN_AGE, List.of("16")),
                new EligibilityRule(RuleType.PROVINCE, List.of("ON", "XX")),
                new EligibilityRule(RuleType.MIN_AGE, List.of("21")),
                new EligibilityRule(RuleType.SEGMENT, List.of()),
                new EligibilityRule(RuleType.MIN_TENURE_MONTHS, List.of("6", "12"))));
        assertEquals(List.of(
                "eligibility[0].values",
                "eligibility[1].values",
                "eligibility[2].type",
                "eligibility[3].values",
                "eligibility[4].values"), fields(draft));
    }

    @Test
    void ruleValuesMustBeNumbersWhereExpected() {
        OfferDraft draft = Fixtures.withRules(Fixtures.draft(), List.of(
                new EligibilityRule(RuleType.MIN_TENURE_MONTHS, List.of("twelve"))));
        List<Violation> violations = validator.validate(draft);
        assertEquals(1, violations.size());
        assertEquals("must be a whole number", violations.get(0).message());
    }

    @Test
    void checksTheAudience() {
        OfferDraft draft = Fixtures.withAudience(Fixtures.draft(), new Audience("mass retail", List.of("FAX"), 60));
        assertEquals(List.of("audience.channels", "audience.controlGroupPercent", "audience.segmentCode"), fields(draft));
        assertEquals(List.of("audience"), fields(Fixtures.withAudience(Fixtures.draft(), null)));
        assertEquals(List.of("audience.channels"),
                fields(Fixtures.withAudience(Fixtures.draft(), new Audience("MASS_RETAIL", List.of(), 0))));
    }

    @Test
    void reportsMissingFields() {
        OfferContent empty = new OfferContent(" ", null, null, null, null, null, null);
        assertEquals(List.of("budgetCap", "discountPercent", "endDate", "name", "productCode", "startDate"),
                fields(Fixtures.withContent(Fixtures.draft(), empty)));
    }
}
