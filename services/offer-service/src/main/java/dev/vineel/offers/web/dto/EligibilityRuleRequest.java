package dev.vineel.offers.web.dto;

import dev.vineel.offers.domain.RuleType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

public record EligibilityRuleRequest(
        @NotNull RuleType type,
        @NotNull @Size(min = 1, max = 20) List<@NotBlank @Size(max = 40) String> values) {
}
