package dev.vineel.offers.domain;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Finds offers for the same product whose date ranges overlap. Ranges are
 * inclusive on both ends, so an offer ending on the 30th overlaps one that
 * starts on the 30th.
 */
public final class OverlapChecker {

    private OverlapChecker() {
    }

    public static boolean overlaps(LocalDate aStart, LocalDate aEnd, LocalDate bStart, LocalDate bEnd) {
        return !aStart.isAfter(bEnd) && !bStart.isAfter(aEnd);
    }

    /**
     * Returns the offers that conflict with the given product and date range,
     * ordered by start date. {@code excludeOfferId} skips the offer being
     * edited. An incomplete or inverted range has no conflicts; that problem
     * is reported by {@link OfferValidator} instead.
     */
    public static List<OfferSummary> conflicts(String productCode, LocalDate start, LocalDate end,
                                               UUID excludeOfferId, Collection<OfferSummary> existing) {
        if (productCode == null || start == null || end == null || end.isBefore(start)) {
            return List.of();
        }
        return existing.stream()
                .filter(o -> !Objects.equals(o.id(), excludeOfferId))
                .filter(o -> productCode.equals(o.productCode()))
                .filter(o -> overlaps(start, end, o.startDate(), o.endDate()))
                .sorted(Comparator.comparing(OfferSummary::startDate).thenComparing(OfferSummary::name))
                .toList();
    }
}
