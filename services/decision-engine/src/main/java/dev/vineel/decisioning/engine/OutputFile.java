package dev.vineel.decisioning.engine;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;

/** A CSV output that counts its data rows and hashes its bytes while writing. */
final class OutputFile implements AutoCloseable {

    final Path path;
    private final MessageDigest digest = Hashing.sha256();
    private final BufferedWriter out;
    private long rows;
    private String sha256;

    OutputFile(Path path, String header) throws IOException {
        this.path = path;
        OutputStream file = Files.newOutputStream(path);
        this.out = new BufferedWriter(new OutputStreamWriter(new DigestOutputStream(file, digest), StandardCharsets.UTF_8), 1 << 16);
        out.write(header);
        out.write('\n');
    }

    /** Appends text holding {@code count} complete rows, each ending with a newline. */
    void append(CharSequence text, long count) throws IOException {
        out.append(text);
        rows += count;
    }

    void appendRow(String row) throws IOException {
        out.write(row);
        out.write('\n');
        rows++;
    }

    long rows() {
        return rows;
    }

    String sha256() {
        return sha256;
    }

    @Override
    public void close() throws IOException {
        if (sha256 == null) {
            out.close();
            sha256 = HexFormat.of().formatHex(digest.digest());
        }
    }
}
