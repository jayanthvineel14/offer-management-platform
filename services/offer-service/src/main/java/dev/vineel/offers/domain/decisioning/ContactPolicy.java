package dev.vineel.offers.domain.decisioning;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Contact-frequency rules every run is decided under. Per channel: minimum
 * days since the last contact and maximum contacts in 7 and 30 days. Across
 * channels: a 30-day cap, a cool-off after any offer, and how many offers one
 * customer may receive per run. The values are illustrative defaults.
 */
public record ContactPolicy(int coolOffDays, int globalMax30d, int maxOffersPerCustomer,
                            Map<String, ChannelLimits> channels) {

    public record ChannelLimits(int minDaysBetween, int max7d, int max30d) {
    }

    public ContactPolicy {
        channels = Map.copyOf(channels);
    }

    public static ContactPolicy defaults() {
        Map<String, ChannelLimits> channels = new LinkedHashMap<>();
        channels.put("EMAIL", new ChannelLimits(3, 2, 6));
        channels.put("SMS", new ChannelLimits(7, 1, 2));
        channels.put("PUSH", new ChannelLimits(2, 3, 8));
        channels.put("DIRECT_MAIL", new ChannelLimits(21, 1, 1));
        return new ContactPolicy(14, 10, 2, channels);
    }
}
