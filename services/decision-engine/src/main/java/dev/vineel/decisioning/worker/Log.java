package dev.vineel.decisioning.worker;

import dev.vineel.decisioning.json.JsonWriter;

import java.time.Instant;

/** One JSON object per line on stdout, matching the other services' log format. */
public final class Log {

    private Log() {
    }

    public static void info(String message, Object... keyValues) {
        write("INFO", message, keyValues);
    }

    public static void warn(String message, Object... keyValues) {
        write("WARN", message, keyValues);
    }

    public static void error(String message, Object... keyValues) {
        write("ERROR", message, keyValues);
    }

    private static void write(String level, String message, Object... keyValues) {
        StringBuilder sb = new StringBuilder("{\"time\":");
        JsonWriter.quote(sb, Instant.now().toString());
        sb.append(",\"level\":");
        JsonWriter.quote(sb, level);
        sb.append(",\"msg\":");
        JsonWriter.quote(sb, message);
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            sb.append(',');
            JsonWriter.quote(sb, String.valueOf(keyValues[i]));
            sb.append(':');
            Object v = keyValues[i + 1];
            if (v instanceof Number || v instanceof Boolean) {
                sb.append(v);
            } else {
                JsonWriter.quote(sb, String.valueOf(v));
            }
        }
        sb.append('}');
        synchronized (System.out) {
            System.out.println(sb);
        }
    }
}
