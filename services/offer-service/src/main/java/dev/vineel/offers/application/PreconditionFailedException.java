package dev.vineel.offers.application;

/** The If-Match precondition is missing or does not match the current version. Maps to 412. */
public class PreconditionFailedException extends RuntimeException {

    public PreconditionFailedException(String message) {
        super(message);
    }
}
