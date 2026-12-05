package dev.vineel.offers.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Business validation of an offer draft. Request-shape checks (required
 * fields, lengths) also run as Bean Validation at the API edge; the rules
 * here are the ones that need domain knowledge, such as product discount caps
 * and cross-field date checks, and they are the source of truth.
 */
public final class OfferValidator {

    public static final int MAX_NAME_LENGTH = 120;
    public static final int MAX_CONTROL_GROUP_PERCENT = 50;
    public static final Set<String> PROVINCES = Set.of(
            "AB", "BC", "MB", "NB", "NL", "NS", "NT", "NU", "ON", "PE", "QC", "SK", "YT");
    public static final Set<String> CHANNELS = Set.of("EMAIL", "SMS", "PUSH", "IN_APP");

    private static final Pattern CODE = Pattern.compile("[A-Z0-9_]{2,40}");

    private final ProductCatalog catalog;

    public OfferValidator(ProductCatalog catalog) {
        this.catalog = catalog;
    }

    public List<Violation> validate(OfferDraft draft) {
        List<Violation> violations = new ArrayList<>();
        if (draft == null || draft.content() == null) {
            violations.add(new Violation("content", "is required"));
            return violations;
        }
        validateContent(draft.content(), violations);
        validateAudience(draft.audience(), violations);
        violations.sort(Comparator.comparing(Violation::field));
        return violations;
    }

    private void validateContent(OfferContent c, List<Violation> v) {
        if (c.name() == null || c.name().isBlank()) {
            v.add(new Violation("name", "must not be blank"));
        } else if (c.name().length() > MAX_NAME_LENGTH) {
            v.add(new Violation("name", "must be at most " + MAX_NAME_LENGTH + " characters"));
        }

        Optional<Product> product = catalog.find(c.productCode());
        if (product.isEmpty()) {
            v.add(new Violation("productCode", "is not a known product"));
        }

        BigDecimal discount = c.discountPercent();
        if (discount == null) {
            v.add(new Violation("discountPercent", "is required"));
        } else if (discount.signum() <= 0) {
            v.add(new Violation("discountPercent", "must be greater than 0"));
        } else if (product.isPresent() && discount.compareTo(product.get().maxDiscountPercent()) > 0) {
            v.add(new Violation("discountPercent", "must not exceed the "
                    + CanonicalJson.normalize(product.get().maxDiscountPercent()) + "% cap for " + product.get().code()));
        }

        if (c.startDate() == null) {
            v.add(new Violation("startDate", "is required"));
        }
        if (c.endDate() == null) {
            v.add(new Violation("endDate", "is required"));
        }
        if (c.startDate() != null && c.endDate() != null && !c.endDate().isAfter(c.startDate())) {
            v.add(new Violation("endDate", "must be after the start date"));
        }

        if (c.budgetCap() == null) {
            v.add(new Violation("budgetCap", "is required"));
        } else if (c.budgetCap().signum() <= 0) {
            v.add(new Violation("budgetCap", "must be greater than 0"));
        }

        validateRules(c.eligibility(), v);
    }

    private void validateRules(List<EligibilityRule> rules, List<Violation> v) {
        Set<RuleType> seen = EnumSet.noneOf(RuleType.class);
        for (int i = 0; i < rules.size(); i++) {
            EligibilityRule rule = rules.get(i);
            String prefix = "eligibility[" + i + "]";
            if (rule.type() == null) {
                v.add(new Violation(prefix + ".type", "is required"));
                continue;
            }
            if (!seen.add(rule.type())) {
                v.add(new Violation(prefix + ".type", "duplicates an earlier " + rule.type() + " rule"));
            }
            List<String> values = rule.values();
            String field = prefix + ".values";
            if (values.isEmpty()) {
                v.add(new Violation(field, "must contain at least one value"));
                continue;
            }
            switch (rule.type()) {
                case MIN_AGE -> checkSingleInteger(values, field, 18, 120, v);
                case MIN_TENURE_MONTHS -> checkSingleInteger(values, field, 0, 600, v);
                case PROVINCE -> values.stream()
                        .filter(p -> !PROVINCES.contains(p))
                        .findFirst()
                        .ifPresent(p -> v.add(new Violation(field, p + " is not a Canadian province or territory code")));
                case SEGMENT -> values.stream()
                        .filter(s -> !CODE.matcher(s).matches())
                        .findFirst()
                        .ifPresent(s -> v.add(new Violation(field, "segment codes use A-Z, 0-9 and _ (2-40 characters)")));
            }
        }
    }

    private static void checkSingleInteger(List<String> values, String field, int min, int max, List<Violation> v) {
        if (values.size() != 1) {
            v.add(new Violation(field, "must contain exactly one value"));
            return;
        }
        try {
            int n = Integer.parseInt(values.get(0));
            if (n < min || n > max) {
                v.add(new Violation(field, "must be between " + min + " and " + max));
            }
        } catch (NumberFormatException e) {
            v.add(new Violation(field, "must be a whole number"));
        }
    }

    private static void validateAudience(Audience a, List<Violation> v) {
        if (a == null) {
            v.add(new Violation("audience", "is required"));
            return;
        }
        if (a.segmentCode() == null || !CODE.matcher(a.segmentCode()).matches()) {
            v.add(new Violation("audience.segmentCode", "segment codes use A-Z, 0-9 and _ (2-40 characters)"));
        }
        if (a.channels().isEmpty()) {
            v.add(new Violation("audience.channels", "must contain at least one channel"));
        } else {
            a.channels().stream()
                    .filter(ch -> !CHANNELS.contains(ch))
                    .findFirst()
                    .ifPresent(ch -> v.add(new Violation("audience.channels", ch + " is not a supported channel")));
        }
        if (a.controlGroupPercent() < 0 || a.controlGroupPercent() > MAX_CONTROL_GROUP_PERCENT) {
            v.add(new Violation("audience.controlGroupPercent", "must be between 0 and " + MAX_CONTROL_GROUP_PERCENT));
        }
    }
}
