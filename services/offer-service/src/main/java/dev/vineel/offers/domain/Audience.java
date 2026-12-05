package dev.vineel.offers.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Who receives the offer, through which channels, and how it competes with
 * other offers. A share of the eligible customers can be held back as a
 * control group to measure lift.
 *
 * @param segmentCode marketing segment the offer targets, or {@code ALL}
 * @param priority    higher wins arbitration when a customer qualifies for several offers
 * @param valueScore  expected value, breaks ties between offers of equal priority
 * @param audienceCap most customers one decision run may select for the offer
 */
public record Audience(
        String segmentCode,
        List<String> channels,
        int controlGroupPercent,
        int priority,
        BigDecimal valueScore,
        long audienceCap) {

    public static final String ALL_SEGMENTS = "ALL";

    public Audience {
        segmentCode = segmentCode == null ? null : segmentCode.trim();
        channels = channels == null ? List.of() : channels.stream()
                .filter(Objects::nonNull)
                .map(c -> c.trim().toUpperCase(Locale.ROOT))
                .filter(c -> !c.isEmpty())
                .distinct()
                .sorted()
                .toList();
    }
}
