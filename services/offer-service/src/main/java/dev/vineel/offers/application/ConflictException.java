package dev.vineel.offers.application;

/** The request is valid but conflicts with the resource's current state. Maps to 409. */
public class ConflictException extends RuntimeException {

    private final String code;

    public ConflictException(String code, String message) {
        super(message);
        this.code = code;
    }

    /** A stable machine-readable reason, for example {@code approval_hash_mismatch}. */
    public String code() {
        return code;
    }
}
