package dev.vineel.offers.web.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Body of POST /internal/outbox/{eventId}/fail. {@code attempts} is the
 * relay's running total for the event; {@code permanent} asks for immediate
 * dead-lettering when retrying cannot help.
 */
public record FailureRequest(
        @Size(max = 4000) String reason,
        @NotNull @Min(0) @Max(1000) Integer attempts,
        Boolean permanent) {

    public boolean permanentFailure() {
        return Boolean.TRUE.equals(permanent);
    }
}
