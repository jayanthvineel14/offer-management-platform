package dev.vineel.offers.domain;

/** Value types of product terms. Numbers are held as {@link java.math.BigDecimal}. */
public enum TermType {
    DECIMAL,
    INTEGER,
    CHOICE,
    BOOLEAN
}
