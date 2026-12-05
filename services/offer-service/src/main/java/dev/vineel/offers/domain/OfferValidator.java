package dev.vineel.offers.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Business validation of an offer draft. Request-shape checks (required
 * fields, lengths) also run as Bean Validation at the API edge; the rules
 * here need domain knowledge, such as the selected product's terms schema,
 * its required disclaimer wording and each channel's content limits, and they
 * are the source of truth.
 */
public final class OfferValidator {

    public static final int MAX_NAME_LENGTH = 120;
    public static final int MAX_CONTROL_GROUP_PERCENT = 50;
    public static final int MAX_PRIORITY = 100;
    public static final BigDecimal MAX_VALUE_SCORE = new BigDecimal("1000000");
    public static final long MAX_AUDIENCE_CAP = 5_000_000;
    public static final int MIN_DISCLAIMER_LENGTH = 20;
    public static final int MAX_DISCLAIMER_LENGTH = 1_500;
    public static final Set<String> CHANNELS = Set.of("EMAIL", "SMS", "PUSH", "DIRECT_MAIL");

    private static final Pattern CODE = Pattern.compile("[A-Z0-9_]{2,40}");
    private static final Pattern PRODUCT_CODE = Pattern.compile("[A-Z0-9_-]{2,40}");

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
        Optional<Product> product = catalog.find(draft.content().productCode());
        validateContent(draft.content(), product, violations);
        validateAudience(draft.audience(), violations);
        product.ifPresent(p -> {
            validateTerms(p, draft.content().terms(), violations);
            validateDisclaimer(p, draft.content().disclaimer(), violations);
        });
        validateMessages(draft.content().messages(), draft.audience(), violations);
        violations.sort(Comparator.comparing(Violation::field).thenComparing(Violation::message));
        return violations;
    }

    private void validateContent(OfferContent c, Optional<Product> product, List<Violation> v) {
        if (c.name() == null || c.name().isBlank()) {
            v.add(new Violation("name", "must not be blank"));
        } else if (c.name().length() > MAX_NAME_LENGTH) {
            v.add(new Violation("name", "must be at most " + MAX_NAME_LENGTH + " characters"));
        }
        if (product.isEmpty()) {
            v.add(new Violation("productCode", "is not a known product"));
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

    /** Checks every term against the product's schema, then the rules between terms. */
    void validateTerms(Product product, Map<String, Object> terms, List<Violation> v) {
        for (String name : terms.keySet()) {
            if (product.term(name).isEmpty()) {
                v.add(new Violation("terms." + name, "is not a term of " + product.code()));
            }
        }
        Set<String> valid = new HashSet<>();
        for (TermField field : product.terms()) {
            String path = "terms." + field.name();
            Object value = terms.get(field.name());
            if (value == null) {
                if (field.required()) {
                    v.add(new Violation(path, "is required"));
                }
                continue;
            }
            String problem = checkTerm(field, value);
            if (problem == null) {
                valid.add(field.name());
            } else {
                v.add(new Violation(path, problem));
            }
        }
        for (TermConstraint rule : product.constraints()) {
            switch (rule.kind()) {
                case AT_MOST -> {
                    if (valid.contains(rule.field()) && valid.contains(rule.other())) {
                        BigDecimal low = (BigDecimal) terms.get(rule.field());
                        BigDecimal high = (BigDecimal) terms.get(rule.other());
                        if (low.compareTo(high) > 0) {
                            v.add(new Violation("terms." + rule.other(), "must be at least "
                                    + label(product, rule.field()) + " (" + CanonicalJson.normalize(low) + ")"));
                        }
                    }
                }
                case REQUIRES -> {
                    if (terms.containsKey(rule.field()) && !terms.containsKey(rule.other())) {
                        v.add(new Violation("terms." + rule.other(), "is required when "
                                + label(product, rule.field()) + " is set"));
                    }
                }
            }
        }
    }

    private static String checkTerm(TermField field, Object value) {
        switch (field.type()) {
            case BOOLEAN -> {
                return value instanceof Boolean ? null : "must be true or false";
            }
            case CHOICE -> {
                if (!(value instanceof String s) || !field.options().contains(s)) {
                    return "must be one of " + String.join(", ", field.options());
                }
                return null;
            }
            default -> {
                if (!(value instanceof BigDecimal number)) {
                    return "must be a number";
                }
                if (field.type() == TermType.INTEGER && number.stripTrailingZeros().scale() > 0) {
                    return "must be a whole number";
                }
                if (number.stripTrailingZeros().scale() > field.scale()) {
                    return "must have at most " + field.scale() + " decimal places";
                }
                if (!field.options().isEmpty() && !field.options().contains(CanonicalJson.normalize(number))) {
                    return "must be one of " + String.join(", ", field.options());
                }
                if (field.min() != null && field.max() != null
                        && (number.compareTo(field.min()) < 0 || number.compareTo(field.max()) > 0)) {
                    return "must be between " + CanonicalJson.normalize(field.min()) + " and "
                            + CanonicalJson.normalize(field.max());
                }
                return null;
            }
        }
    }

    private static String label(Product product, String term) {
        return product.term(term).map(TermField::label).orElse(term).toLowerCase(Locale.ROOT);
    }

    private static void validateDisclaimer(Product product, String disclaimer, List<Violation> v) {
        if (disclaimer == null || disclaimer.isEmpty()) {
            v.add(new Violation("disclaimer", "is required"));
            return;
        }
        if (disclaimer.length() < MIN_DISCLAIMER_LENGTH || disclaimer.length() > MAX_DISCLAIMER_LENGTH) {
            v.add(new Violation("disclaimer", "must be " + MIN_DISCLAIMER_LENGTH + " to " + MAX_DISCLAIMER_LENGTH
                    + " characters"));
            return;
        }
        String lower = disclaimer.toLowerCase(Locale.ROOT);
        for (String phrase : product.disclaimerPhrases()) {
            if (!lower.contains(phrase.toLowerCase(Locale.ROOT))) {
                v.add(new Violation("disclaimer", "must mention \"" + phrase + "\" for "
                        + product.type().label().toLowerCase(Locale.ROOT) + " offers"));
            }
        }
    }

    /** Every channel of the audience needs a message within that channel's limits, and no other channel may have one. */
    private static void validateMessages(Map<String, Message> messages, Audience audience, List<Violation> v) {
        List<String> channels = audience == null ? List.of() : audience.channels();
        for (String channel : messages.keySet()) {
            if (!channels.contains(channel)) {
                v.add(new Violation("messages." + channel, "is not a channel of this offer's audience"));
            }
        }
        for (String channel : channels) {
            Optional<ChannelRule> rule = ChannelRule.of(channel);
            if (rule.isEmpty()) {
                continue;
            }
            String path = "messages." + channel;
            Message message = messages.get(channel);
            if (message == null) {
                v.add(new Violation(path, "is required for the " + channel + " channel"));
                continue;
            }
            checkMessage(rule.get(), message, path, v);
        }
    }

    private static void checkMessage(ChannelRule rule, Message message, String path, List<Violation> v) {
        if (rule.hasSubject()) {
            if (message.subject() == null) {
                v.add(new Violation(path + ".subject", "is required"));
            } else if (message.subject().length() > rule.subjectMax()) {
                v.add(new Violation(path + ".subject", "must be at most " + rule.subjectMax()
                        + " characters (has " + message.subject().length() + ")"));
            }
        } else if (message.subject() != null) {
            v.add(new Violation(path + ".subject", "is not used for " + rule.channel()));
        }
        if (message.body() == null) {
            v.add(new Violation(path + ".body", "is required"));
            return;
        }
        if (message.body().length() > rule.bodyMax()) {
            v.add(new Violation(path + ".body", "must be at most " + rule.bodyMax()
                    + " characters (has " + message.body().length() + ")"));
        }
        if (rule.requiredText() != null && !message.body().contains(rule.requiredText())) {
            v.add(new Violation(path + ".body", "must include " + rule.requiredText() + " (" + rule.requiredTextPurpose() + ")"));
        }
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
                case MIN_AGE, MAX_AGE -> checkSingleInteger(values, field, 18, 120, v);
                case MIN_TENURE_MONTHS -> checkSingleInteger(values, field, 0, 600, v);
                case PROVINCE -> firstNotIn(values, Vocabulary.PROVINCES)
                        .ifPresent(p -> v.add(new Violation(field, p + " is not a Canadian province or territory code")));
                case LANGUAGE -> firstNotIn(values, Vocabulary.LANGUAGES)
                        .ifPresent(p -> v.add(new Violation(field, p + " is not a supported language (EN, FR)")));
                case CREDIT_SCORE_BAND -> firstNotIn(values, Set.copyOf(Vocabulary.CREDIT_SCORE_BANDS))
                        .ifPresent(p -> v.add(new Violation(field, p + " is not a credit score band; use one of "
                                + String.join(", ", Vocabulary.CREDIT_SCORE_BANDS))));
                case INCOME_BAND -> firstNotIn(values, Set.copyOf(Vocabulary.INCOME_BANDS))
                        .ifPresent(p -> v.add(new Violation(field, p + " is not an income band; use one of "
                                + String.join(", ", Vocabulary.INCOME_BANDS))));
                case SEGMENT -> values.stream()
                        .filter(s -> !CODE.matcher(s).matches())
                        .findFirst()
                        .ifPresent(s -> v.add(new Violation(field, "segment codes use A-Z, 0-9 and _ (2-40 characters)")));
                case HOLDS_ANY, HOLDS_NONE -> values.stream()
                        .filter(s -> !PRODUCT_CODE.matcher(s).matches() || !isHoldingCode(s))
                        .findFirst()
                        .ifPresent(s -> v.add(new Violation(field, s + " is not a known product")));
            }
        }
    }

    private boolean isHoldingCode(String code) {
        return catalog.find(code).isPresent() || Vocabulary.HOLDING_ONLY_CODES.contains(code);
    }

    private static Optional<String> firstNotIn(List<String> values, Set<String> allowed) {
        return values.stream().filter(s -> !allowed.contains(s)).findFirst();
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
        if (a.priority() < 0 || a.priority() > MAX_PRIORITY) {
            v.add(new Violation("audience.priority", "must be between 0 and " + MAX_PRIORITY));
        }
        if (a.valueScore() == null) {
            v.add(new Violation("audience.valueScore", "is required"));
        } else if (a.valueScore().signum() < 0 || a.valueScore().compareTo(MAX_VALUE_SCORE) > 0
                || a.valueScore().stripTrailingZeros().scale() > 2) {
            v.add(new Violation("audience.valueScore", "must be between 0 and 1000000 with at most 2 decimal places"));
        }
        if (a.audienceCap() < 1 || a.audienceCap() > MAX_AUDIENCE_CAP) {
            v.add(new Violation("audience.audienceCap", "must be between 1 and " + MAX_AUDIENCE_CAP));
        }
    }
}
