package dev.vineel.offers.application;

/** The requested offer or outbox event does not exist. Maps to 404. */
public class NotFoundException extends RuntimeException {

    public NotFoundException(String message) {
        super(message);
    }
}
