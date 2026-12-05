package dev.vineel.offers.domain;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * The commercial terms and the customer-facing content of an offer.
 *
 * @param terms      product-specific terms keyed by the product's term names; numbers are held as BigDecimal
 * @param disclaimer the legal disclaimer shown with every message
 * @param messages   message per channel, keyed by channel name
 */
public record OfferContent(
        String name,
        String productCode,
        LocalDate startDate,
        LocalDate endDate,
        BigDecimal budgetCap,
        Map<String, Object> terms,
        String disclaimer,
        Map<String, Message> messages,
        List<EligibilityRule> eligibility) {

    public OfferContent {
        name = name == null ? null : name.trim();
        disclaimer = disclaimer == null ? null : disclaimer.strip();
        terms = normalizeTerms(terms);
        messages = normalizeMessages(messages);
        eligibility = eligibility == null ? List.of() : List.copyOf(eligibility);
    }

    /**
     * Numbers become BigDecimal whatever JSON library produced them, so a
     * value read back from storage hashes exactly like the value submitted.
     */
    private static Map<String, Object> normalizeTerms(Map<String, ?> terms) {
        TreeMap<String, Object> out = new TreeMap<>();
        if (terms != null) {
            terms.forEach((key, value) -> {
                if (key == null || value == null) {
                    return;
                }
                if (value instanceof BigDecimal d) {
                    out.put(key, d);
                } else if (value instanceof Integer || value instanceof Long || value instanceof Short
                        || value instanceof Byte || value instanceof BigInteger
                        || value instanceof Double || value instanceof Float) {
                    out.put(key, new BigDecimal(value.toString()));
                } else if (value instanceof String s) {
                    out.put(key, s.trim());
                } else {
                    out.put(key, value);
                }
            });
        }
        return Collections.unmodifiableMap(out);
    }

    private static Map<String, Message> normalizeMessages(Map<String, Message> messages) {
        TreeMap<String, Message> out = new TreeMap<>();
        if (messages != null) {
            messages.forEach((channel, message) -> {
                if (channel != null && message != null) {
                    out.put(channel.trim().toUpperCase(Locale.ROOT), message);
                }
            });
        }
        return Collections.unmodifiableMap(out);
    }
}
