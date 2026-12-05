package dev.vineel.offers.web.dto;

import dev.vineel.offers.domain.Audience;
import dev.vineel.offers.domain.EligibilityRule;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferDraft;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Body of POST and PUT /api/v1/offers. These annotations check the shape of
 * the request; business rules such as discount caps and date order live in
 * the domain validator.
 */
public record OfferRequest(
        @NotBlank @Size(max = 120) String name,
        @NotBlank @Size(max = 40) String productCode,
        @NotNull @DecimalMin(value = "0", inclusive = false) @DecimalMax("100") @Digits(integer = 3, fraction = 2)
        BigDecimal discountPercent,
        @NotNull LocalDate startDate,
        @NotNull LocalDate endDate,
        @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
        BigDecimal budgetCap,
        @NotNull @Size(max = 10) List<@NotNull @Valid EligibilityRuleRequest> eligibility,
        @NotNull @Valid AudienceRequest audience) {

    public OfferDraft toDraft() {
        List<EligibilityRule> rules = eligibility.stream()
                .map(r -> new EligibilityRule(r.type(), r.values()))
                .toList();
        OfferContent content = new OfferContent(name, productCode, discountPercent, startDate, endDate, budgetCap, rules);
        return new OfferDraft(content, new Audience(audience.segmentCode(), audience.channels(), audience.controlGroupPercent()));
    }
}
