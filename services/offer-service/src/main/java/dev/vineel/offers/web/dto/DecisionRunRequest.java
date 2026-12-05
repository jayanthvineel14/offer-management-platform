package dev.vineel.offers.web.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Body of POST /api/v1/decision-runs. A blank campaign salt defaults to the send month. */
public record DecisionRunRequest(
        @NotNull @Size(min = 1, max = 20) List<@NotNull UUID> offerIds,
        @NotNull LocalDate sendDate,
        @Size(max = 64) String campaignSalt) {
}
