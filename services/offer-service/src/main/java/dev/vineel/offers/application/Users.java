package dev.vineel.offers.application;

import dev.vineel.offers.domain.Violation;

import java.util.List;

/** The acting user, as given by the X-User header. */
public final class Users {

    public static final int MAX_LENGTH = 100;

    private Users() {
    }

    /** Returns the trimmed user name, or throws a validation error naming the header. */
    public static String require(String user) {
        if (user == null || user.isBlank()) {
            throw new ValidationException(List.of(new Violation("X-User", "header is required")));
        }
        String trimmed = user.trim();
        if (trimmed.length() > MAX_LENGTH) {
            throw new ValidationException(List.of(new Violation("X-User", "must be at most " + MAX_LENGTH + " characters")));
        }
        return trimmed;
    }
}
