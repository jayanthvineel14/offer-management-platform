package dev.vineel.offers.application;

import dev.vineel.offers.domain.Violation;

import java.util.List;

/** The offer breaks one or more business rules. Maps to 400 with field errors. */
public class ValidationException extends RuntimeException {

    private final List<Violation> violations;

    public ValidationException(List<Violation> violations) {
        super("Offer validation failed: " + violations.size() + " problem(s)");
        this.violations = List.copyOf(violations);
    }

    public List<Violation> violations() {
        return violations;
    }
}
