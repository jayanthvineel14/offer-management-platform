package dev.vineel.decisioning.snapshot;

/** A snapshot row that does not match the format. The row is skipped and counted. */
public class InvalidRowException extends Exception {

    public InvalidRowException(String message) {
        super(message, null, false, false);
    }
}
