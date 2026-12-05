package dev.vineel.offers.domain;

/** Kinds of eligibility rule an offer can carry. All rules of an offer must hold. */
public enum RuleType {
    /** Customer belongs to one of the listed marketing segments. */
    SEGMENT,
    /** Customer is at least this many years old (single value). */
    MIN_AGE,
    /** Customer is at most this many years old (single value). */
    MAX_AGE,
    /** Customer lives in one of the listed provinces or territories. */
    PROVINCE,
    /** Customer has held a relationship for at least this many months (single value). */
    MIN_TENURE_MONTHS,
    /** Customer's preferred language is one of the listed (EN, FR). */
    LANGUAGE,
    /** Customer's credit score band is one of the listed. */
    CREDIT_SCORE_BAND,
    /** Customer's income band is one of the listed. */
    INCOME_BAND,
    /** Customer holds at least one of the listed products. */
    HOLDS_ANY,
    /** Customer holds none of the listed products. */
    HOLDS_NONE
}
