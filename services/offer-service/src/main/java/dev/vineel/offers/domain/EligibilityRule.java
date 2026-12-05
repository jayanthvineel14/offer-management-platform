package dev.vineel.offers.domain;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * One eligibility rule. Values are treated as a set: they are trimmed,
 * upper-cased, de-duplicated and sorted, so ["qc", "ON"] and ["ON", "QC"]
 * describe the same rule and hash the same.
 */
public record EligibilityRule(RuleType type, List<String> values) {

    public EligibilityRule {
        values = values == null ? List.of() : values.stream()
                .filter(Objects::nonNull)
                .map(v -> v.trim().toUpperCase(Locale.ROOT))
                .filter(v -> !v.isEmpty())
                .distinct()
                .sorted()
                .toList();
    }
}
