package dev.vineel.decisioning.snapshot;

import dev.vineel.decisioning.json.Json;
import dev.vineel.decisioning.json.JsonException;
import dev.vineel.decisioning.json.JsonValue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

/**
 * The control file shipped with a snapshot extract: the date the data was
 * taken and how many customer rows it holds. A run fails if the row count it
 * reads differs, which catches truncated or partially copied files.
 */
public record SnapshotControl(LocalDate asOf, long rows) {

    public static SnapshotControl read(Path snapshot) throws IOException {
        Path control = Path.of(SnapshotFormat.controlFileFor(snapshot.toString()));
        if (!Files.exists(control)) {
            throw new IOException("snapshot control file " + control + " is missing");
        }
        try {
            JsonValue root = JsonValue.root(Json.parse(Files.readString(control, StandardCharsets.UTF_8)));
            long rows = root.field("rows").asLong();
            if (rows < 0) {
                throw root.field("rows").error("must not be negative");
            }
            return new SnapshotControl(root.field("asOf").asDate(), rows);
        } catch (JsonException e) {
            throw new IOException("snapshot control file " + control + ": " + e.getMessage(), e);
        }
    }

    public void write(Path snapshot) throws IOException {
        String json = "{\"asOf\": \"" + asOf + "\", \"rows\": " + rows + "}\n";
        Files.writeString(Path.of(SnapshotFormat.controlFileFor(snapshot.toString())), json, StandardCharsets.UTF_8);
    }
}
