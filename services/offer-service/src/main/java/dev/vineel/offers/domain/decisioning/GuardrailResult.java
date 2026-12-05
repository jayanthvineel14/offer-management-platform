package dev.vineel.offers.domain.decisioning;

import java.util.UUID;

/**
 * One evaluated guardrail. {@code offerId} and {@code channel} are set for
 * checks that apply to a single offer or audience.
 */
public record GuardrailResult(String code, GuardrailOutcome outcome, UUID offerId, String channel, String detail) {

    public static final String OFFER_UNCHANGED = "OFFER_UNCHANGED";
    public static final String ACTIVE_WINDOW = "ACTIVE_WINDOW";
    public static final String SEND_DATE = "SEND_DATE";
    public static final String MAX_AUDIENCE = "MAX_AUDIENCE";
    public static final String AUDIENCE_DRIFT = "AUDIENCE_DRIFT";
    public static final String SEED_LIST = "SEED_LIST";
}
