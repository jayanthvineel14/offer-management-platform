package dev.vineel.offers.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** The commercial terms of an offer. */
public record OfferContent(
        String name,
        String productCode,
        BigDecimal discountPercent,
        LocalDate startDate,
        LocalDate endDate,
        BigDecimal budgetCap,
        List<EligibilityRule> eligibility) {

    public OfferContent {
        name = name == null ? null : name.trim();
        eligibility = eligibility == null ? List.of() : List.copyOf(eligibility);
    }
}
