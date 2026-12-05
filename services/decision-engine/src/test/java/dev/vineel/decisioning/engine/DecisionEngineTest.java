package dev.vineel.decisioning.engine;

import dev.vineel.decisioning.TestSupport;
import dev.vineel.decisioning.TestSupport.Offer;
import dev.vineel.decisioning.json.Json;
import dev.vineel.decisioning.json.JsonValue;
import dev.vineel.decisioning.manifest.RunManifest;
import dev.vineel.decisioning.snapshot.SnapshotControl;
import dev.vineel.decisioning.snapshot.SnapshotGenerator;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DecisionEngineTest {

    private static final LocalDate AS_OF = LocalDate.of(2026, 3, 30);

    private static RunManifest manifest(long cardCap, long renewalCap) {
        return RunManifest.parse(TestSupport.manifest("engine-test", 2,
                new Offer("card").channels("EMAIL", "SMS").priority(80).cap(cardCap).control(5)
                        .eligibility("{\"all\": [{\"attribute\": \"creditScoreBand\", \"op\": \"atLeast\", \"value\": \"GOOD\"}]}"),
                new Offer("gic").product("GIC-TERM").channels("EMAIL", "DIRECT_MAIL").priority(50).control(10)
                        .personalization("[\"language\", \"province\", \"segment\"]")
                        .eligibility("{\"all\": [{\"attribute\": \"age\", \"op\": \"gte\", \"value\": 55}]}"),
                new Offer("renewal").product("MTG-RENEWAL").channels("EMAIL", "DIRECT_MAIL").priority(90)
                        .cap(renewalCap).holding("{\"requiresAnyOf\": [\"MTG\"]}"),
                new Offer("hisa").product("HISA").channels("PUSH").priority(40).personalization("[]")));
    }

    private static DecisionEngine.Outcome run(RunManifest m, Path snapshot, Path out, int threads, int chunk)
            throws IOException {
        return DecisionEngine.run(m, snapshot, null, out, new DecisionEngine.Options(threads, chunk, 0));
    }

    private static List<String> rows(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file);
        return lines.subList(1, lines.size());
    }

    private static List<String> keys(Path file) throws IOException {
        return rows(file).stream().map(row -> row.split(",", 2)[0]).collect(Collectors.toList());
    }

    @Test
    void outputsAreByteIdenticalForAnyThreadCountAndChunkSize() throws IOException {
        Path dir = TestSupport.tempDir();
        try {
            Path snapshot = dir.resolve("customers.csv.gz");
            SnapshotGenerator.generate(snapshot, 20_000, 5, AS_OF);
            RunManifest m = manifest(1_500, 800);
            Path reference = dir.resolve("t1");
            run(m, snapshot, reference, 1, 10_000);
            List<String> names = TestSupport.fileNames(reference);
            assertEquals(9, names.size(), names.toString());

            JsonValue summary = JsonValue.root(Json.parse(Files.readString(reference.resolve("summary.json"))));
            long capDrops = 0;
            for (JsonValue offer : summary.field("offers").items()) {
                capDrops += offer.field("stages").items().get(7).field("dropped").asLong();
            }
            assertTrue(capDrops > 0, "the caps must bind so the capped path is exercised");

            int[][] configs = {{2, 333}, {4, 4_096}, {3, 7}};
            for (int[] config : configs) {
                Path out = dir.resolve("t" + config[0] + "-" + config[1]);
                run(m, snapshot, out, config[0], config[1]);
                assertEquals(names, TestSupport.fileNames(out));
                for (String name : names) {
                    assertEquals(-1L, Files.mismatch(reference.resolve(name), out.resolve(name)),
                            name + " differs with " + config[0] + " threads and chunks of " + config[1]);
                }
            }
        } finally {
            TestSupport.delete(dir);
        }
    }

    @Test
    void theAudienceCapKeepsTheLowestRankedCustomers() throws IOException {
        Path dir = TestSupport.tempDir();
        try {
            Path snapshot = dir.resolve("customers.csv.gz");
            SnapshotGenerator.generate(snapshot, 10_000, 9, AS_OF);
            run(manifest(1_000_000, 1_000_000), snapshot, dir.resolve("open"), 2, 1_000);
            run(manifest(1_000_000, 300), snapshot, dir.resolve("capped"), 2, 1_000);

            String file = "audience-renewal-EMAIL.csv";
            String mailFile = "audience-renewal-DIRECT_MAIL.csv";
            // Winners of the uncapped run, ranked the way the engine documents it.
            Set<String> winners = new java.util.LinkedHashSet<>();
            winners.addAll(keys(dir.resolve("open").resolve(file)));
            winners.addAll(keys(dir.resolve("open").resolve(mailFile)));
            assertTrue(winners.size() > 300, "renewal must have more winners than the cap: " + winners.size());
            long seed = Hashing.sha256Prefix("engine-test:renewal");
            List<String> ranked = new ArrayList<>(winners);
            ranked.sort(Comparator.comparingLong((String k) ->
                    Hashing.mix64(Hashing.sha256Prefix("engine-test:" + k) ^ seed) ^ Long.MIN_VALUE));
            Set<String> expected = Set.copyOf(ranked.subList(0, 300));

            Set<String> kept = new java.util.HashSet<>(keys(dir.resolve("capped").resolve(file)));
            kept.addAll(keys(dir.resolve("capped").resolve(mailFile)));
            assertEquals(expected, kept);

            List<String> openEmail = keys(dir.resolve("open").resolve(file));
            List<String> cappedEmail = keys(dir.resolve("capped").resolve(file));
            assertEquals(openEmail.stream().filter(expected::contains).collect(Collectors.toList()), cappedEmail,
                    "capped rows keep their input order");

            JsonValue renewal = JsonValue.root(Json.parse(Files.readString(dir.resolve("capped").resolve("summary.json"))))
                    .field("offers").items().get(2);
            assertEquals(300, renewal.field("audience").asLong());
            assertEquals(winners.size() - 300, renewal.field("stages").items().get(7).field("dropped").asLong());
        } finally {
            TestSupport.delete(dir);
        }
    }

    @Test
    void summaryHashesDescribeTheFilesOnDisk() throws Exception {
        Path dir = TestSupport.tempDir();
        try {
            Path snapshot = dir.resolve("customers.csv.gz");
            SnapshotGenerator.generate(snapshot, 3_000, 4, AS_OF);
            DecisionEngine.Outcome outcome = run(manifest(1_000_000, 1_000_000), snapshot, dir.resolve("out"), 2, 500);
            JsonValue summary = JsonValue.root(Json.parse(outcome.summaryJson()));
            assertEquals(sha256(snapshot), summary.field("snapshot").field("sha256").asString());
            assertEquals(3_000, summary.field("snapshot").field("rows").asLong());
            long contacts = 0;
            for (JsonValue f : summary.field("files").field("audiences").items()) {
                Path file = dir.resolve("out").resolve(f.field("file").asString());
                assertEquals(sha256(file), f.field("sha256").asString());
                assertEquals(rows(file).size(), f.field("rows").asLong());
                contacts += f.field("rows").asLong();
            }
            assertEquals(contacts, outcome.contacts());
            assertEquals(contacts, summary.field("totals").field("contacts").asLong());
            Path control = dir.resolve("out").resolve(DecisionEngine.CONTROL_FILE);
            assertEquals(sha256(control), summary.field("files").field("controlGroup").field("sha256").asString());
            assertTrue(rows(control).size() > 0);
        } finally {
            TestSupport.delete(dir);
        }
    }

    @Test
    void aSnapshotShorterThanItsControlFileFailsAndLeavesNoOutputs() throws IOException {
        Path dir = TestSupport.tempDir();
        try {
            Path snapshot = dir.resolve("customers.csv.gz");
            SnapshotGenerator.generate(snapshot, 1_000, 4, AS_OF);
            new SnapshotControl(AS_OF, 1_001).write(snapshot);
            Path out = dir.resolve("out");
            IOException e = assertThrows(IOException.class, () -> run(manifest(10, 10), snapshot, out, 2, 100));
            assertEquals("snapshot control file expects 1001 rows but 1000 were read; the extract may be incomplete",
                    e.getMessage());
            assertFalse(Files.exists(out));
        } finally {
            TestSupport.delete(dir);
        }
    }

    @Test
    void invalidRowsBeyondTheLimitRejectTheRun() throws IOException {
        Path dir = TestSupport.tempDir();
        try {
            Path snapshot = dir.resolve("customers.csv");
            SnapshotGenerator.generate(snapshot, 500, 4, AS_OF);
            Files.writeString(snapshot, "not,a,valid,row\n", java.nio.file.StandardOpenOption.APPEND);
            new SnapshotControl(AS_OF, 501).write(snapshot);
            IOException e = assertThrows(IOException.class, () -> run(manifest(10, 10), snapshot, dir.resolve("strict"), 1, 100));
            assertEquals("1 snapshot rows failed validation (limit 0): line 502: expected 31 columns, found 4", e.getMessage());

            DecisionEngine.Outcome lenient = DecisionEngine.run(manifest(10, 10), snapshot, null, dir.resolve("lenient"),
                    new DecisionEngine.Options(1, 100, 1));
            assertEquals(500, lenient.rows());
            assertEquals(1, lenient.invalidRows());
        } finally {
            TestSupport.delete(dir);
        }
    }

    @Test
    void refusesToWriteIntoANonEmptyDirectory() throws IOException {
        Path dir = TestSupport.tempDir();
        try {
            Path snapshot = dir.resolve("customers.csv.gz");
            SnapshotGenerator.generate(snapshot, 10, 4, AS_OF);
            Path out = Files.createDirectory(dir.resolve("out"));
            Files.writeString(out.resolve("keep.txt"), "keep");
            IOException e = assertThrows(IOException.class, () -> run(manifest(10, 10), snapshot, out, 1, 10));
            assertTrue(e.getMessage().endsWith("is not empty"));
            assertEquals("keep", Files.readString(out.resolve("keep.txt")));
        } finally {
            TestSupport.delete(dir);
        }
    }

    @Test
    void rejectsASnapshotTakenAfterTheSendDateOrWithTheWrongHeader() throws IOException {
        Path dir = TestSupport.tempDir();
        try {
            Path future = dir.resolve("future.csv.gz");
            SnapshotGenerator.generate(future, 10, 4, LocalDate.of(2026, 4, 2));
            assertEquals("snapshot is dated 2026-04-02, after the send date 2026-04-01",
                    assertThrows(IOException.class, () -> run(manifest(10, 10), future, dir.resolve("a"), 1, 10)).getMessage());

            Path headerless = dir.resolve("headerless.csv");
            Files.writeString(headerless, "customer_key,age\n");
            new SnapshotControl(AS_OF, 0).write(headerless);
            assertTrue(assertThrows(IOException.class, () -> run(manifest(10, 10), headerless, dir.resolve("b"), 1, 10))
                    .getMessage().startsWith("snapshot header does not match"));
        } finally {
            TestSupport.delete(dir);
        }
    }

    private static String sha256(Path file) throws Exception {
        return HexFormat.of().formatHex(Hashing.sha256().digest(Files.readAllBytes(file)));
    }
}
