package dev.vineel.offers.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Content limits of one channel. A subject maximum of 0 means the channel has
 * no subject (SMS). {@code requiredText} must appear in the body: the email
 * unsubscribe link and the SMS opt-out keyword, so every commercial message
 * carries a working way to withdraw consent.
 */
public record ChannelRule(String channel, String subjectLabel, int subjectMax, int bodyMax, String requiredText,
                          String requiredTextPurpose) {

    private static final Map<String, ChannelRule> RULES = new LinkedHashMap<>();

    static {
        add(new ChannelRule("EMAIL", "Subject line", 60, 2_000, "%%unsub_center_url%%", "the unsubscribe link"));
        add(new ChannelRule("SMS", null, 0, 160, "STOP", "the opt-out keyword"));
        add(new ChannelRule("PUSH", "Title", 40, 120, null, null));
        add(new ChannelRule("DIRECT_MAIL", "Headline", 80, 2_000, null, null));
    }

    private static void add(ChannelRule rule) {
        RULES.put(rule.channel(), rule);
    }

    public static Optional<ChannelRule> of(String channel) {
        return Optional.ofNullable(RULES.get(channel));
    }

    public static List<ChannelRule> all() {
        return List.copyOf(RULES.values());
    }

    public boolean hasSubject() {
        return subjectMax > 0;
    }
}
