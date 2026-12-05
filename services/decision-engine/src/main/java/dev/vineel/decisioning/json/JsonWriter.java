package dev.vineel.decisioning.json;

import java.math.BigDecimal;

/**
 * Streaming JSON writer with two-space indentation. Output depends only on
 * the sequence of calls, which keeps run summaries byte-for-byte reproducible.
 */
public final class JsonWriter {

    private final StringBuilder out = new StringBuilder();
    /** One entry per open container: true once it has a member. */
    private final java.util.ArrayDeque<boolean[]> stack = new java.util.ArrayDeque<>();
    private boolean afterName;

    public JsonWriter beginObject() {
        beforeValue();
        out.append('{');
        stack.push(new boolean[1]);
        return this;
    }

    public JsonWriter endObject() {
        return close('}');
    }

    public JsonWriter beginArray() {
        beforeValue();
        out.append('[');
        stack.push(new boolean[1]);
        return this;
    }

    public JsonWriter endArray() {
        return close(']');
    }

    public JsonWriter name(String name) {
        if (stack.isEmpty() || afterName) {
            throw new IllegalStateException("name() outside an object");
        }
        separate();
        quote(out, name);
        out.append(": ");
        afterName = true;
        return this;
    }

    public JsonWriter value(String s) {
        beforeValue();
        if (s == null) {
            out.append("null");
        } else {
            quote(out, s);
        }
        return this;
    }

    public JsonWriter value(long n) {
        beforeValue();
        out.append(n);
        return this;
    }

    public JsonWriter value(boolean b) {
        beforeValue();
        out.append(b);
        return this;
    }

    public JsonWriter value(BigDecimal d) {
        beforeValue();
        out.append(d == null ? "null" : d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString());
        return this;
    }

    public JsonWriter field(String name, String s) {
        return name(name).value(s);
    }

    public JsonWriter field(String name, long n) {
        return name(name).value(n);
    }

    public JsonWriter field(String name, boolean b) {
        return name(name).value(b);
    }

    public JsonWriter field(String name, BigDecimal d) {
        return name(name).value(d);
    }

    /** The document so far, with a trailing newline once the root value is closed. */
    public String toJson() {
        if (!stack.isEmpty()) {
            throw new IllegalStateException("unclosed object or array");
        }
        return out + "\n";
    }

    private JsonWriter close(char c) {
        boolean[] state = stack.pop();
        if (state[0]) {
            newline();
        }
        out.append(c);
        return this;
    }

    private void beforeValue() {
        if (afterName) {
            afterName = false;
            return;
        }
        if (!stack.isEmpty()) {
            separate();
        }
    }

    private void separate() {
        boolean[] state = stack.peek();
        if (state[0]) {
            out.append(',');
        }
        state[0] = true;
        newline();
    }

    private void newline() {
        out.append('\n');
        out.append("  ".repeat(stack.size()));
    }

    public static void quote(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
