package dev.vineel.offers.application;

/** The approver is the person who made the change being approved. Maps to 403. */
public class MakerCheckerViolationException extends RuntimeException {

    public MakerCheckerViolationException(String message) {
        super(message);
    }
}
