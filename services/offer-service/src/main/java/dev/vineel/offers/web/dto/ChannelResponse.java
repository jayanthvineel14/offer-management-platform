package dev.vineel.offers.web.dto;

import dev.vineel.offers.domain.ChannelRule;

/** Content limits of a channel, shown next to the message fields in the web app. */
public record ChannelResponse(String channel, String subjectLabel, int subjectMax, int bodyMax, String requiredText,
                              String requiredTextPurpose) {

    public static ChannelResponse from(ChannelRule r) {
        return new ChannelResponse(r.channel(), r.subjectLabel(), r.subjectMax(), r.bodyMax(), r.requiredText(),
                r.requiredTextPurpose());
    }
}
