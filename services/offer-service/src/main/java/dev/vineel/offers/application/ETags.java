package dev.vineel.offers.application;

import java.util.OptionalInt;

/**
 * Entity tags for offers. The tag is the content version, so it changes on
 * every edit. Status changes do not alter content and keep the same tag.
 */
public final class ETags {

    private ETags() {
    }

    public static String of(int version) {
        return "\"" + version + "\"";
    }

    /**
     * Parses a single If-Match value such as {@code "3"}, {@code W/"3"} or
     * {@code 3}. Lists and {@code *} are rejected: publishing must name the
     * exact version the caller reviewed.
     */
    public static OptionalInt parseVersion(String header) {
        if (header == null) {
            return OptionalInt.empty();
        }
        String value = header.trim();
        if (value.startsWith("W/")) {
            value = value.substring(2);
        }
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            value = value.substring(1, value.length() - 1);
        }
        if (value.isEmpty() || value.length() > 9 || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return OptionalInt.empty();
        }
        int version = Integer.parseInt(value);
        return version > 0 ? OptionalInt.of(version) : OptionalInt.empty();
    }
}
