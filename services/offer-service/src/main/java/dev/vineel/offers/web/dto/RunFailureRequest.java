package dev.vineel.offers.web.dto;

import jakarta.validation.constraints.Size;

/** Body of POST /internal/decision-runs/{id}/fail. */
public record RunFailureRequest(@Size(max = 4000) String reason) {
}
