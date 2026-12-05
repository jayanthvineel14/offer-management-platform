package dev.vineel.offers.web.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import dev.vineel.offers.domain.decisioning.RunResult;

import java.util.List;
import java.util.UUID;

/**
 * The parts of the decision engine's summary.json that offer-service checks.
 * The full document is stored as it was received and shown in the web app.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EngineSummary(String runId, String manifestSha256, List<Offer> offers, Files files) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Offer(UUID offerId, int version, String contentHash, long audience) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Files(List<AudienceFile> audiences, ControlGroup controlGroup) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AudienceFile(UUID offerId, String channel, String file, long rows, String sha256) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ControlGroup(String file, long rows, String sha256) {
    }

    public RunResult toResult() {
        if (runId == null || manifestSha256 == null || offers == null || files == null || files.audiences() == null) {
            throw new IllegalArgumentException("summary is missing runId, manifestSha256, offers or files");
        }
        return new RunResult(runId, manifestSha256,
                offers.stream().map(o -> new RunResult.OfferResult(o.offerId(), o.version(), o.contentHash(), o.audience())).toList(),
                files.audiences().stream()
                        .map(f -> new RunResult.AudienceFile(f.offerId(), f.channel(), f.file(), f.rows(), f.sha256()))
                        .toList(),
                files.controlGroup() == null ? 0 : files.controlGroup().rows());
    }
}
