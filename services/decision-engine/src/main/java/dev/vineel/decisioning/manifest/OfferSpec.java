package dev.vineel.decisioning.manifest;

import dev.vineel.decisioning.json.JsonValue;
import dev.vineel.decisioning.model.Channel;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * One approved offer version as the engine receives it. Everything the
 * decision needs is in here, resolved by offer-service from its catalog, so
 * the engine keeps no product data of its own.
 *
 * @param channels        channels in order of preference for this offer
 * @param priority        higher wins arbitration
 * @param valueScore      breaks ties between equal priorities, higher wins
 * @param audienceCap     most customers the offer may reach in this run
 * @param minimumAge      product minimum age
 * @param ageOfMajority   when true the customer must also be of age in their province
 * @param excludeIfHolds  product codes that conflict with this offer
 * @param requiresAnyOf   product codes of which the customer must hold one (empty: no requirement)
 * @param personalization snapshot fields copied into the audience file
 * @param eligibility     the rule tree, compiled by {@link dev.vineel.decisioning.rules.RuleCompiler}
 */
public record OfferSpec(
        String offerId,
        int version,
        String contentHash,
        String productCode,
        List<Channel> channels,
        int priority,
        BigDecimal valueScore,
        long audienceCap,
        int controlGroupPercent,
        int minimumAge,
        boolean ageOfMajority,
        List<String> excludeIfHolds,
        List<String> requiresAnyOf,
        LocalDate startDate,
        LocalDate endDate,
        List<String> personalization,
        JsonValue eligibility) {
}
