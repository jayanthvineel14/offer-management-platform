package dev.vineel.offers.domain.decisioning;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * One audience file of a run: the customers selected for an offer on one
 * channel. {@code previousRowCount} is the size of the last delivered audience
 * for the same offer and channel, the baseline for the drift check.
 * {@code expectedRows} adds the seed contacts and is what Marketing Cloud must
 * report back.
 */
public record RunAudience(
        UUID runId,
        UUID offerId,
        String channel,
        String fileName,
        String fileSha256,
        long rowCount,
        Long previousRowCount,
        AudienceStatus status,
        UUID eventId,
        Long expectedRows,
        Long acceptedRows,
        String lastError,
        OffsetDateTime updatedAt) {

    public RunAudience queued(UUID event, long expected, OffsetDateTime now) {
        return new RunAudience(runId, offerId, channel, fileName, fileSha256, rowCount, previousRowCount,
                AudienceStatus.QUEUED, event, expected, acceptedRows, lastError, now);
    }

    public RunAudience settled(AudienceStatus newStatus, Long accepted, String error, OffsetDateTime now) {
        return new RunAudience(runId, offerId, channel, fileName, fileSha256, rowCount, previousRowCount,
                newStatus, eventId, expectedRows, accepted, error, now);
    }
}
