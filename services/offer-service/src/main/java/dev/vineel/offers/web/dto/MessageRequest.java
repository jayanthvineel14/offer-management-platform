package dev.vineel.offers.web.dto;

import jakarta.validation.constraints.Size;

/** One channel's message. Channel-specific limits are checked by the domain validator. */
public record MessageRequest(@Size(max = 200) String subject, @Size(max = 4000) String body) {
}
