package dev.vineel.decisioning.json;

/** Malformed JSON, or a JSON value of the wrong shape. The message names the path or offset. */
public class JsonException extends RuntimeException {

    public JsonException(String message) {
        super(message);
    }
}
