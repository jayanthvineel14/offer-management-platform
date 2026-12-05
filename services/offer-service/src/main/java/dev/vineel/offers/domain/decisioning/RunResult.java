package dev.vineel.offers.domain.decisioning;

import java.util.List;
import java.util.UUID;

/**
 * What the decision engine reports for a run: which offer versions it
 * decided, how many customers each reached, and the audience files it wrote
 * with their row counts and SHA-256.
 */
public record RunResult(String runId, String manifestSha256, List<OfferResult> offers, List<AudienceFile> files,
                        long controlGroupRows) {

    public RunResult {
        offers = List.copyOf(offers);
        files = List.copyOf(files);
    }

    /** {@code audience} counts customers (not contacts) after the audience cap. */
    public record OfferResult(UUID offerId, int version, String contentHash, long audience) {
    }

    public record AudienceFile(UUID offerId, String channel, String file, long rows, String sha256) {
    }
}
