package dev.vineel.offers.web.dto;

import java.util.List;

/** Result of an overlap check: other offers for the same product with intersecting dates. */
public record OverlapResponse(boolean overlapping, List<OfferSummaryResponse> conflicts) {

    public static OverlapResponse of(List<OfferSummaryResponse> conflicts) {
        return new OverlapResponse(!conflicts.isEmpty(), conflicts);
    }
}
