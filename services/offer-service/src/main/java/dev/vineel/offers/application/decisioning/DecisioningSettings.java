package dev.vineel.offers.application.decisioning;

import dev.vineel.offers.domain.decisioning.ContactPolicy;
import dev.vineel.offers.domain.decisioning.GuardrailEvaluator;

import java.time.Duration;

/**
 * @param guardrails  drift threshold, platform audience ceiling and seed contacts
 * @param policy      contact-frequency rules written into every manifest
 * @param claimLease  how long the engine may hold a run before another engine may claim it again
 */
public record DecisioningSettings(GuardrailEvaluator.Settings guardrails, ContactPolicy policy, Duration claimLease) {
}
