package dev.vineel.decisioning.manifest;

import dev.vineel.decisioning.model.Channel;

import java.util.EnumMap;
import java.util.Map;

/**
 * Contact-frequency rules for a run: per-channel limits, a global cap on
 * contacts in 30 days across all channels, and a cool-off after any offer.
 */
public record ContactPolicy(int coolOffDays, int globalMax30d, Map<Channel, ChannelPolicy> channels) {

    public ContactPolicy {
        channels = Map.copyOf(channels);
    }

    /** Defaults used when a manifest does not set a policy. */
    public static ContactPolicy defaults() {
        Map<Channel, ChannelPolicy> channels = new EnumMap<>(Channel.class);
        channels.put(Channel.EMAIL, new ChannelPolicy(3, 2, 6));
        channels.put(Channel.SMS, new ChannelPolicy(7, 1, 2));
        channels.put(Channel.PUSH, new ChannelPolicy(2, 3, 8));
        channels.put(Channel.DIRECT_MAIL, new ChannelPolicy(21, 1, 1));
        return new ContactPolicy(14, 10, channels);
    }

    public ChannelPolicy channel(Channel channel) {
        return channels.get(channel);
    }
}
