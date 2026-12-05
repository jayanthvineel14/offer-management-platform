package dev.vineel.offers.domain;

/**
 * A validation problem tied to a request field. Field paths use the API's
 * JSON names, for example {@code endDate} or {@code eligibility[1].values}.
 */
public record Violation(String field, String message) {
}
