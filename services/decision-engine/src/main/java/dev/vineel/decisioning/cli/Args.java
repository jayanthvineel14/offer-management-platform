package dev.vineel.decisioning.cli;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Parses {@code --name value} pairs and rejects options a command does not know. */
final class Args {

    private final Map<String, String> values = new HashMap<>();

    Args(String[] args, int from, Set<String> allowed) {
        for (int i = from; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--") || i + 1 >= args.length) {
                throw new IllegalArgumentException("expected --option value, got " + arg);
            }
            String name = arg.substring(2);
            if (!allowed.contains(name)) {
                throw new IllegalArgumentException("unknown option --" + name + "; expected one of " + allowed);
            }
            values.put(name, args[++i]);
        }
    }

    String required(String name) {
        String v = values.get(name);
        if (v == null) {
            throw new IllegalArgumentException("--" + name + " is required");
        }
        return v;
    }

    String optional(String name, String fallback) {
        return values.getOrDefault(name, fallback);
    }

    long number(String name, long fallback, long min) {
        String v = values.get(name);
        if (v == null) {
            return fallback;
        }
        try {
            long n = Long.parseLong(v.replace("_", ""));
            if (n < min) {
                throw new IllegalArgumentException("--" + name + " must be at least " + min);
            }
            return n;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--" + name + " must be a whole number, got " + v);
        }
    }

    LocalDate date(String name, LocalDate fallback) {
        String v = values.get(name);
        if (v == null) {
            return fallback;
        }
        try {
            return LocalDate.parse(v);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("--" + name + " must be a date (yyyy-mm-dd), got " + v);
        }
    }
}
