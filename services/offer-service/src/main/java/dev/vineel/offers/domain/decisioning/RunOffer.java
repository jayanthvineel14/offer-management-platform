package dev.vineel.offers.domain.decisioning;

import java.util.UUID;

/** The approved offer version and content hash a run is bound to. */
public record RunOffer(UUID runId, UUID offerId, int version, String contentHash) {
}
