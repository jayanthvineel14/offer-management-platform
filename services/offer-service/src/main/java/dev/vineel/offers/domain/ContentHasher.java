package dev.vineel.offers.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Computes the SHA-256 fingerprint an approval is bound to. The hash covers
 * the terms, the disclaimer, every channel's message and the audience, so
 * changing a subject line or who receives an offer requires a new approval
 * just like changing a rate.
 */
public final class ContentHasher {

    private ContentHasher() {
    }

    public static String sha256Hex(OfferDraft draft) {
        String canonical = CanonicalJson.write(canonicalForm(draft));
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** The structure that gets hashed. Rule order does not matter, so rules are sorted by type. */
    public static Map<String, Object> canonicalForm(OfferDraft draft) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("content", contentMap(draft.content()));
        root.put("audience", audienceMap(draft.audience()));
        return root;
    }

    public static Map<String, Object> contentMap(OfferContent c) {
        if (c == null) {
            return null;
        }
        List<EligibilityRule> rules = new ArrayList<>(c.eligibility());
        rules.sort(Comparator.comparing((EligibilityRule r) -> r.type() == null ? "" : r.type().name())
                .thenComparing(r -> String.join(",", r.values())));
        List<Map<String, Object>> ruleMaps = new ArrayList<>();
        for (EligibilityRule rule : rules) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", rule.type());
            m.put("values", rule.values());
            ruleMaps.add(m);
        }
        Map<String, Object> messages = new LinkedHashMap<>();
        c.messages().forEach((channel, message) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("subject", message.subject());
            m.put("body", message.body());
            messages.put(channel, m);
        });
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", c.name());
        m.put("productCode", c.productCode());
        m.put("startDate", c.startDate());
        m.put("endDate", c.endDate());
        m.put("budgetCap", c.budgetCap());
        m.put("terms", c.terms());
        m.put("disclaimer", c.disclaimer());
        m.put("messages", messages);
        m.put("eligibility", ruleMaps);
        return m;
    }

    public static Map<String, Object> audienceMap(Audience a) {
        if (a == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("segmentCode", a.segmentCode());
        m.put("channels", a.channels());
        m.put("controlGroupPercent", a.controlGroupPercent());
        m.put("priority", a.priority());
        m.put("valueScore", a.valueScore());
        m.put("audienceCap", a.audienceCap());
        return m;
    }
}
