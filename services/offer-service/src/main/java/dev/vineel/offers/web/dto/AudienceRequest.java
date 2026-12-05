package dev.vineel.offers.web.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

public record AudienceRequest(
        @NotBlank @Size(max = 40) String segmentCode,
        @NotNull @Size(min = 1, max = 4) List<@NotBlank String> channels,
        @NotNull @Min(0) @Max(50) Integer controlGroupPercent) {
}
