package dev.vineel.offers.web.dto;

import dev.vineel.offers.domain.Audience;
import dev.vineel.offers.domain.EligibilityRule;
import dev.vineel.offers.domain.Message;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferDraft;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Body of POST and PUT /api/v1/offers. These annotations check the shape of
 * the request; business rules such as the product's term bounds, disclaimer
 * wording, channel limits and date order live in the domain validator.
 */
public record OfferRequest(
        @NotBlank @Size(max = 120) String name,
        @NotBlank @Size(max = 40) String productCode,
        @NotNull LocalDate startDate,
        @NotNull LocalDate endDate,
        @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
        BigDecimal budgetCap,
        @NotNull @Size(max = 20) Map<String, Object> terms,
        @NotBlank @Size(max = 1500) String disclaimer,
        @NotNull @Size(max = 4) Map<String, @NotNull @Valid MessageRequest> messages,
        @NotNull @Size(max = 10) List<@NotNull @Valid EligibilityRuleRequest> eligibility,
        @NotNull @Valid AudienceRequest audience) {

    public OfferDraft toDraft() {
        List<EligibilityRule> rules = eligibility.stream()
                .map(r -> new EligibilityRule(r.type(), r.values()))
                .toList();
        Map<String, Message> channelMessages = new LinkedHashMap<>();
        messages.forEach((channel, m) -> channelMessages.put(channel, new Message(m.subject(), m.body())));
        OfferContent content = new OfferContent(name, productCode, startDate, endDate, budgetCap, terms, disclaimer,
                channelMessages, rules);
        return new OfferDraft(content, new Audience(audience.segmentCode(), audience.channels(),
                audience.controlGroupPercent(), audience.priority(), audience.valueScore(), audience.audienceCap()));
    }
}
