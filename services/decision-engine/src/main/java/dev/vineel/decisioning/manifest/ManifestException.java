package dev.vineel.decisioning.manifest;

import java.util.List;

/** A run manifest that cannot be executed. Every problem found is listed. */
public class ManifestException extends RuntimeException {

    private final List<String> problems;

    public ManifestException(List<String> problems) {
        super("Invalid run manifest: " + String.join("; ", problems));
        this.problems = List.copyOf(problems);
    }

    public List<String> problems() {
        return problems;
    }
}
