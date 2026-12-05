package dev.vineel.decisioning.manifest;

import dev.vineel.decisioning.json.Json;
import dev.vineel.decisioning.json.JsonException;
import dev.vineel.decisioning.json.JsonValue;
import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.model.Vocabulary;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The input of one decision run: which approved offer versions compete, for
 * which send date, under which contact policy.
 *
 * <p>{@code sha256} is the hash of the exact manifest bytes. The run summary
 * echoes it so offer-service can confirm the result belongs to the manifest it
 * issued.
 */
public record RunManifest(
        String runId,
        String campaignSalt,
        LocalDate sendDate,
        int maxOffersPerCustomer,
        ContactPolicy contactPolicy,
        List<OfferSpec> offers,
        String sha256) {

    /** Snapshot fields an offer may copy into its audience file. Nothing that identifies or scores a person. */
    public static final List<String> PERSONALIZATION_FIELDS = List.of("language", "province", "segment", "tenureMonths");

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,63}");
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    public static RunManifest parse(String json) {
        List<String> problems = new ArrayList<>();
        JsonValue root;
        try {
            root = JsonValue.root(Json.parse(json));
            root.fields();
        } catch (JsonException e) {
            throw new ManifestException(List.of(e.getMessage()));
        }

        String runId = attempt(problems, () -> id(root.field("runId")));
        String salt = attempt(problems, () -> nonBlank(root.field("campaignSalt"), 100));
        LocalDate sendDate = attempt(problems, () -> root.field("sendDate").asDate());
        Integer maxOffers = attempt(problems, () -> range(root.field("maxOffersPerCustomer"), 1, Channel.count(), 2));
        ContactPolicy policy = attempt(problems, () -> contactPolicy(root.field("contactPolicy")));

        List<OfferSpec> offers = new ArrayList<>();
        List<JsonValue> items = attempt(problems, () -> root.field("offers").items());
        if (items != null) {
            if (items.isEmpty()) {
                problems.add("offers: at least one offer is required");
            }
            Set<String> ids = new HashSet<>();
            for (JsonValue item : items) {
                OfferSpec offer = attempt(problems, () -> offer(item, sendDate));
                if (offer != null) {
                    if (!ids.add(offer.offerId())) {
                        problems.add(item.path() + ".offerId: duplicates an earlier offer");
                    }
                    offers.add(offer);
                }
            }
        }
        if (!problems.isEmpty()) {
            throw new ManifestException(problems);
        }
        return new RunManifest(runId, salt, sendDate, maxOffers, policy, List.copyOf(offers), sha256(json));
    }

    private static OfferSpec offer(JsonValue o, LocalDate sendDate) {
        String offerId = id(o.field("offerId"));
        int version = range(o.field("version"), 1, Integer.MAX_VALUE, null);
        String hash = o.field("contentHash").asString();
        if (!HASH.matcher(hash).matches()) {
            throw o.field("contentHash").error("expected 64 lower-case hex characters");
        }
        String product = code(o.field("productCode"));
        List<Channel> channels = new ArrayList<>();
        for (JsonValue c : o.field("channels").items()) {
            Channel channel;
            try {
                channel = Channel.parse(c.asString());
            } catch (IllegalArgumentException e) {
                throw c.error(e.getMessage());
            }
            if (channels.contains(channel)) {
                throw c.error("duplicate channel " + channel);
            }
            channels.add(channel);
        }
        if (channels.isEmpty()) {
            throw o.field("channels").error("needs at least one channel");
        }
        int priority = range(o.field("priority"), 0, 1000, null);
        BigDecimal valueScore = o.field("valueScore").asDecimal();
        if (valueScore.signum() < 0) {
            throw o.field("valueScore").error("must not be negative");
        }
        long cap = o.field("audienceCap").asLong();
        if (cap < 1) {
            throw o.field("audienceCap").error("must be at least 1");
        }
        int control = range(o.field("controlGroupPercent"), 0, 50, 0);
        int minimumAge = range(o.field("minimumAge"), 0, 120, 18);
        boolean ageOfMajority = !o.field("ageOfMajority").isPresent() || o.field("ageOfMajority").asBoolean();
        JsonValue holding = o.field("holding");
        List<String> exclude = holding.isPresent() ? codes(holding.field("excludeIfHolds")) : List.of();
        List<String> requires = holding.isPresent() ? codes(holding.field("requiresAnyOf")) : List.of();
        LocalDate start = o.field("startDate").asDate();
        LocalDate end = o.field("endDate").asDate();
        if (end.isBefore(start)) {
            throw o.field("endDate").error("is before startDate");
        }
        if (sendDate != null && (sendDate.isBefore(start) || sendDate.isAfter(end))) {
            throw o.error("offer runs " + start + " to " + end + " and is not active on the send date " + sendDate);
        }
        List<String> personalization = new ArrayList<>();
        if (o.field("personalization").isPresent()) {
            for (JsonValue p : o.field("personalization").items()) {
                String field = p.asString();
                if (!PERSONALIZATION_FIELDS.contains(field)) {
                    throw p.error("\"" + field + "\" may not be sent to the delivery platform; allowed: "
                            + PERSONALIZATION_FIELDS);
                }
                if (personalization.contains(field)) {
                    throw p.error("duplicate field " + field);
                }
                personalization.add(field);
            }
        }
        return new OfferSpec(offerId, version, hash, product, List.copyOf(channels), priority, valueScore, cap,
                control, minimumAge, ageOfMajority, exclude, requires, start, end, List.copyOf(personalization),
                o.field("eligibility"));
    }

    private static ContactPolicy contactPolicy(JsonValue p) {
        ContactPolicy defaults = ContactPolicy.defaults();
        if (!p.isPresent()) {
            return defaults;
        }
        int coolOff = range(p.field("coolOffDays"), 0, 365, defaults.coolOffDays());
        int global = range(p.field("globalMax30d"), 1, 1000, defaults.globalMax30d());
        Map<Channel, ChannelPolicy> channels = new EnumMap<>(Channel.class);
        JsonValue byChannel = p.field("channels");
        for (int i = 0; i < Channel.count(); i++) {
            Channel channel = Channel.byOrdinal(i);
            ChannelPolicy d = defaults.channel(channel);
            JsonValue c = byChannel.isPresent() ? byChannel.field(channel.name()) : byChannel;
            if (!c.isPresent()) {
                channels.put(channel, d);
                continue;
            }
            channels.put(channel, new ChannelPolicy(
                    range(c.field("minDaysBetween"), 0, 365, d.minDaysBetween()),
                    range(c.field("max7d"), 1, 100, d.max7d()),
                    range(c.field("max30d"), 1, 1000, d.max30d())));
        }
        if (byChannel.isPresent()) {
            for (String name : byChannel.fields().keySet()) {
                try {
                    Channel.parse(name);
                } catch (IllegalArgumentException e) {
                    throw byChannel.error(e.getMessage());
                }
            }
        }
        return new ContactPolicy(coolOff, global, channels);
    }

    private static int range(JsonValue v, int min, int max, Integer fallback) {
        if (!v.isPresent() && fallback != null) {
            return fallback;
        }
        int n = v.asInt();
        if (n < min || n > max) {
            throw v.error("must be between " + min + " and " + max);
        }
        return n;
    }

    private static String id(JsonValue v) {
        String s = v.asString();
        if (!ID.matcher(s).matches()) {
            throw v.error("must be 1-64 characters of A-Z, a-z, 0-9 and '-'");
        }
        return s;
    }

    private static String code(JsonValue v) {
        String s = v.asString();
        if (!Vocabulary.isCode(s)) {
            throw v.error("\"" + s + "\" is not a product code");
        }
        return s;
    }

    private static List<String> codes(JsonValue v) {
        if (!v.isPresent()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (JsonValue item : v.items()) {
            out.add(code(item));
        }
        return List.copyOf(out);
    }

    private static String nonBlank(JsonValue v, int maxLength) {
        String s = v.asString();
        if (s.isBlank() || s.length() > maxLength) {
            throw v.error("must be 1-" + maxLength + " characters");
        }
        return s;
    }

    private static <T> T attempt(List<String> problems, java.util.function.Supplier<T> parse) {
        try {
            return parse.get();
        } catch (JsonException e) {
            problems.add(e.getMessage());
            return null;
        }
    }

    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
