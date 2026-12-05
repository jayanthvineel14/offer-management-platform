package dev.vineel.offers.domain;

/** Kinds of eligibility rule an offer can carry. */
public enum RuleType {
    /** Customer belongs to one of the listed marketing segments. */
    SEGMENT,
    /** Customer is at least this many years old (single value). */
    MIN_AGE,
    /** Customer lives in one of the listed provinces or territories. */
    PROVINCE,
    /** Customer has held a relationship for at least this many months (single value). */
    MIN_TENURE_MONTHS
}
