package dev.vineel.offers.domain;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Who receives the offer and through which channels. A share of the segment
 * can be held back as a control group to measure lift.
 */
public record Audience(String segmentCode, List<String> channels, int controlGroupPercent) {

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
