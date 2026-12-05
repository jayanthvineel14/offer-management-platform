package dev.vineel.offers.domain.decisioning;

import dev.vineel.offers.domain.Audience;
import dev.vineel.offers.domain.CanonicalJson;
import dev.vineel.offers.domain.EligibilityRule;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferVersion;
import dev.vineel.offers.domain.Product;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Writes the manifest the decision engine executes: the approved versions it
 * may use, resolved against the product catalog, the eligibility rules
 * translated into the engine's rule language, and the contact policy. The
 * output is canonical JSON, so the same inputs always hash the same.
 */
public final class ManifestWriter {

    /** Order in which a multi-channel offer claims channels when the contact budget is short: cheapest first. */
    public static final List<String> CHANNEL_PREFERENCE = List.of("EMAIL", "PUSH", "SMS", "DIRECT_MAIL");
    /** Snapshot fields copied into every audience file. Nothing that identifies or scores a person. */
    public static final List<String> PERSONALIZATION = List.of("language", "province");

    public record ManifestOffer(OfferVersion version, Product product) {
    }

    private ManifestWriter() {
    }

    public static String write(UUID runId, LocalDate sendDate, String campaignSalt, ContactPolicy policy,
                               List<ManifestOffer> offers) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("runId", runId.toString());
        root.put("campaignSalt", campaignSalt);
        root.put("sendDate", sendDate);
        root.put("maxOffersPerCustomer", policy.maxOffersPerCustomer());
        root.put("contactPolicy", contactPolicy(policy));
        List<ManifestOffer> sorted = new ArrayList<>(offers);
        sorted.sort(Comparator.comparing(m -> m.version().offerId().toString()));
        List<Map<String, Object>> items = new ArrayList<>();
        for (ManifestOffer m : sorted) {
            items.add(offer(m));
        }
        root.put("offers", items);
        return CanonicalJson.write(root);
    }

    private static Map<String, Object> contactPolicy(ContactPolicy policy) {
        Map<String, Object> channels = new LinkedHashMap<>();
        policy.channels().forEach((channel, limits) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("minDaysBetween", limits.minDaysBetween());
            m.put("max7d", limits.max7d());
            m.put("max30d", limits.max30d());
            channels.put(channel, m);
        });
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("coolOffDays", policy.coolOffDays());
        m.put("globalMax30d", policy.globalMax30d());
        m.put("channels", channels);
        return m;
    }

    private static Map<String, Object> offer(ManifestOffer m) {
        OfferContent c = m.version().draft().content();
        Audience a = m.version().draft().audience();
        Product p = m.product();
        Map<String, Object> holding = new LinkedHashMap<>();
        holding.put("excludeIfHolds", p.excludeIfHolds());
        holding.put("requiresAnyOf", p.requiresAnyOf());
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("offerId", m.version().offerId().toString());
        o.put("version", m.version().version());
        o.put("contentHash", m.version().contentHash());
        o.put("productCode", p.code());
        o.put("channels", CHANNEL_PREFERENCE.stream().filter(a.channels()::contains).toList());
        o.put("priority", a.priority());
        o.put("valueScore", a.valueScore());
        o.put("audienceCap", a.audienceCap());
        o.put("controlGroupPercent", a.controlGroupPercent());
        o.put("minimumAge", p.minimumAge());
        o.put("ageOfMajority", p.ageOfMajority());
        o.put("holding", holding);
        o.put("startDate", c.startDate());
        o.put("endDate", c.endDate());
        o.put("personalization", PERSONALIZATION);
        List<Map<String, Object>> clauses = clauses(c, a);
        if (!clauses.isEmpty()) {
            o.put("eligibility", Map.of("all", clauses));
        }
        return o;
    }

    /** The offer's rules as engine clauses, plus a segment clause unless the audience targets every segment. */
    static List<Map<String, Object>> clauses(OfferContent c, Audience a) {
        List<Map<String, Object>> clauses = new ArrayList<>();
        if (a.segmentCode() != null && !Audience.ALL_SEGMENTS.equals(a.segmentCode())) {
            clauses.add(leaf("segment", "in", List.of(a.segmentCode())));
        }
        List<EligibilityRule> rules = new ArrayList<>(c.eligibility());
        rules.sort(Comparator.comparing(r -> r.type().name()));
        for (EligibilityRule rule : rules) {
            List<String> v = rule.values();
            clauses.add(switch (rule.type()) {
                case SEGMENT -> leaf("segment", "in", v);
                case MIN_AGE -> number("age", "gte", v.get(0));
                case MAX_AGE -> number("age", "lte", v.get(0));
                case PROVINCE -> leaf("province", "in", v);
                case MIN_TENURE_MONTHS -> number("tenureMonths", "gte", v.get(0));
                case LANGUAGE -> leaf("language", "in", v);
                case CREDIT_SCORE_BAND -> leaf("creditScoreBand", "in", v);
                case INCOME_BAND -> leaf("incomeBand", "in", v);
                case HOLDS_ANY -> leaf("productsHeld", "holdsAny", v);
                case HOLDS_NONE -> leaf("productsHeld", "holdsNone", v);
            });
        }
        return clauses;
    }

    private static Map<String, Object> leaf(String attribute, String op, List<String> values) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("attribute", attribute);
        m.put("op", op);
        m.put("values", values);
        return m;
    }

    private static Map<String, Object> number(String attribute, String op, String value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("attribute", attribute);
        m.put("op", op);
        m.put("value", Integer.parseInt(value));
        return m;
    }
}
