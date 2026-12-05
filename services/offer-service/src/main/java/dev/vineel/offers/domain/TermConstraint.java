package dev.vineel.offers.domain;

/**
 * A rule between two terms of the same product. {@code AT_MOST}: field must
 * not exceed other (a minimum limit below its maximum). {@code REQUIRES}: when
 * field is set, other must be set too (a promotional rate needs its duration).
 */
public record TermConstraint(Kind kind, String field, String other) {

    public enum Kind {
        AT_MOST,
        REQUIRES
    }

    public static TermConstraint atMost(String field, String other) {
        return new TermConstraint(Kind.AT_MOST, field, other);
    }

    public static TermConstraint requires(String field, String other) {
        return new TermConstraint(Kind.REQUIRES, field, other);
    }
}
