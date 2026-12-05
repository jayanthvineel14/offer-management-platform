package dev.vineel.decisioning.engine;

/** Decision stages in the order a customer-offer pair passes through them. */
public enum Stage {
    HARD_EXCLUSION,
    CONSENT,
    PRODUCT_HOLDING,
    ELIGIBILITY,
    CONTACT_POLICY,
    HOLDOUT,
    ARBITRATION,
    AUDIENCE_CAP
}
