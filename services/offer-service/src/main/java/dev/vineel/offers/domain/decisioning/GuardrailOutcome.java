package dev.vineel.offers.domain.decisioning;

/** Result of one pre-delivery check. FAIL blocks delivery; NEEDS_SECOND_APPROVAL lets only a second person release it. */
public enum GuardrailOutcome {
    PASS,
    NEEDS_SECOND_APPROVAL,
    FAIL
}
