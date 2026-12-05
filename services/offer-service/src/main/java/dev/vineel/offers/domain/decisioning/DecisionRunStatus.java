package dev.vineel.offers.domain.decisioning;

/**
 * Lifecycle of a decision run.
 *
 * <pre>
 * REQUESTED -claim-> RUNNING -result-> AWAITING_APPROVAL -approve-> DELIVERING -all delivered-> DELIVERED
 *                            -result-> BLOCKED (a guardrail failed)               -any failed---> FAILED
 *                            -error--> FAILED       AWAITING_APPROVAL -offer changed-> REJECTED
 * REQUESTED, RUNNING, AWAITING_APPROVAL, BLOCKED -cancel-> CANCELLED
 * </pre>
 */
public enum DecisionRunStatus {
    REQUESTED,
    RUNNING,
    AWAITING_APPROVAL,
    BLOCKED,
    DELIVERING,
    DELIVERED,
    FAILED,
    REJECTED,
    CANCELLED;

    public boolean cancellable() {
        return this == REQUESTED || this == RUNNING || this == AWAITING_APPROVAL || this == BLOCKED;
    }

    public boolean terminal() {
        return this == DELIVERED || this == FAILED || this == REJECTED || this == CANCELLED;
    }
}
