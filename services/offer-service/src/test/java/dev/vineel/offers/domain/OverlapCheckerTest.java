package dev.vineel.offers.domain;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OverlapCheckerTest {

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 3, 1, 0, 0, 0, 0, ZoneOffset.UTC);

    private static OfferSummary offer(String name, String product, String start, String end) {
        return new OfferSummary(UUID.randomUUID(), name, product, LocalDate.parse(start), LocalDate.parse(end),
                OfferStatus.LIVE, 1, NOW);
    }

    @Test
    void rangesAreInclusive() {
        LocalDate a = LocalDate.of(2026, 4, 1);
        LocalDate b = LocalDate.of(2026, 4, 30);
        assertTrue(OverlapChecker.overlaps(a, b, b, b.plusDays(10)));
        assertTrue(OverlapChecker.overlaps(a, b, a.minusDays(10), a));
        assertFalse(OverlapChecker.overlaps(a, b, b.plusDays(1), b.plusDays(10)));
    }

    @Test
    void findsConflictsForTheSameProductOnly() {
        OfferSummary april = offer("April", "CC-CASHBACK", "2026-04-01", "2026-04-30");
        OfferSummary may = offer("May", "CC-CASHBACK", "2026-05-01", "2026-05-31");
        OfferSummary travel = offer("Travel", "CC-TRAVEL", "2026-04-01", "2026-05-31");
        OfferSummary march = offer("March", "CC-CASHBACK", "2026-03-15", "2026-04-02");

        List<OfferSummary> conflicts = OverlapChecker.conflicts("CC-CASHBACK",
                LocalDate.of(2026, 4, 2), LocalDate.of(2026, 5, 1), null, List.of(may, april, travel, march));
        assertEquals(List.of("March", "April", "May"), conflicts.stream().map(OfferSummary::name).toList());
    }

    @Test
    void ignoresTheOfferBeingEdited() {
        OfferSummary april = offer("April", "CC-CASHBACK", "2026-04-01", "2026-04-30");
        assertEquals(List.of(), OverlapChecker.conflicts("CC-CASHBACK",
                LocalDate.of(2026, 4, 1), LocalDate.of(2026, 4, 30), april.id(), List.of(april)));
    }

    @Test
    void incompleteOrInvertedRangesHaveNoConflicts() {
        OfferSummary april = offer("April", "CC-CASHBACK", "2026-04-01", "2026-04-30");
        assertEquals(List.of(), OverlapChecker.conflicts("CC-CASHBACK", null, LocalDate.of(2026, 4, 30), null, List.of(april)));
        assertEquals(List.of(), OverlapChecker.conflicts("CC-CASHBACK",
                LocalDate.of(2026, 4, 30), LocalDate.of(2026, 4, 1), null, List.of(april)));
    }
}
