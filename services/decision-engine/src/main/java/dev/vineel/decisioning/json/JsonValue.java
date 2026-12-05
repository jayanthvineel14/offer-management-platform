package dev.vineel.decisioning.json;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A parsed JSON value together with its path in the document, so that shape
 * errors read like {@code offers[2].channels: expected an array}.
 */
public final class JsonValue {

    private final Object value;
    private final String path;
    private final boolean present;

    private JsonValue(Object value, String path, boolean present) {
        this.value = value;
        this.path = path;
        this.present = present;
    }

    public static JsonValue root(Object value) {
        return new JsonValue(value, "$", true);
    }

    public String path() {
        return path;
    }

    /** False when the field was absent from its object. */
    public boolean isPresent() {
        return present;
    }

    public boolean isNull() {
        return value == null;
    }

    public boolean isObject() {
        return value instanceof Map;
    }

    public JsonValue field(String name) {
        Map<String, Object> map = objectMap();
        String childPath = path.equals("$") ? name : path + "." + name;
        return new JsonValue(map.get(name), childPath, map.containsKey(name));
    }

    public Map<String, JsonValue> fields() {
        Map<String, JsonValue> out = new LinkedHashMap<>();
        for (String name : objectMap().keySet()) {
            out.put(name, field(name));
        }
        return out;
    }

    public List<JsonValue> items() {
        if (!(value instanceof List<?> list)) {
            throw error("expected an array");
        }
        List<JsonValue> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            out.add(new JsonValue(list.get(i), path + "[" + i + "]", true));
        }
        return out;
    }

    public String asString() {
        if (!(value instanceof String s)) {
            throw error(present ? "expected a string" : "is required");
        }
        return s;
    }

    public String asString(String fallback) {
        return present && value != null ? asString() : fallback;
    }

    public BigDecimal asDecimal() {
        if (!(value instanceof BigDecimal d)) {
            throw error(present ? "expected a number" : "is required");
        }
        return d;
    }

    public long asLong() {
        BigDecimal d = asDecimal();
        try {
            return d.longValueExact();
        } catch (ArithmeticException e) {
            throw error("expected a whole number");
        }
    }

    public int asInt() {
        long n = asLong();
        if (n < Integer.MIN_VALUE || n > Integer.MAX_VALUE) {
            throw error("is out of range");
        }
        return (int) n;
    }

    public int asInt(int fallback) {
        return present && value != null ? asInt() : fallback;
    }

    public boolean asBoolean() {
        if (!(value instanceof Boolean b)) {
            throw error(present ? "expected true or false" : "is required");
        }
        return b;
    }

    public LocalDate asDate() {
        String s = asString();
        try {
            return LocalDate.parse(s);
        } catch (DateTimeParseException e) {
            throw error("expected an ISO date (yyyy-mm-dd), got \"" + s + "\"");
        }
    }

    public JsonException error(String message) {
        return new JsonException(path + ": " + message);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> objectMap() {
        if (!(value instanceof Map<?, ?> map)) {
            throw error(present ? "expected an object" : "is required");
        }
        return (Map<String, Object>) map;
    }
}
