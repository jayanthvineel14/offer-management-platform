package dev.vineel.decisioning.engine;

import dev.vineel.decisioning.TestSupport;
import dev.vineel.decisioning.json.Json;
import dev.vineel.decisioning.json.JsonValue;
import dev.vineel.decisioning.manifest.RunManifest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A hand-built snapshot of 27 customers (plus one invalid row), each made to
 * hit one path through the stages; see {@code golden/customers.csv}. The
 * expected audience and control files were worked out independently of the
 * engine, including the hash-based holdout and cap ranking.
 */
class GoldenDatasetTest {

    private static Path golden(String name) {
        return TestSupport.resource("golden/" + name);
    }

    private static DecisionEngine.Outcome run(Path out, int threads, int chunk) throws IOException {
        RunManifest manifest = RunManifest.parse(Files.readString(golden("manifest.json")));
        return DecisionEngine.run(manifest, golden("customers.csv"), golden("history.csv"), out,
                new DecisionEngine.Options(threads, chunk, 1));
    }

    private static List<Long> stageDrops(JsonValue offer) {
        List<Long> drops = new ArrayList<>();
        for (JsonValue stage : offer.field("stages").items()) {
            drops.add(stage.field("dropped").asLong());
        }
        return drops;
    }

    /**
     * Audiences, control group and summary must match byte for byte. The
     * summary pins the format offer-service parses; its contract test reads
     * the same file.
     */
    @Test
    void outputsMatchTheExpectedFiles() throws IOException {
        Path dir = TestSupport.tempDir();
        try {
            Path out = dir.resolve("out");
            run(out, 2, 4);
            Path expected = golden("expected");
            List<String> names = TestSupport.fileNames(expected);
            assertEquals(names, TestSupport.fileNames(out));
            for (String name : names) {
                assertEquals(Files.readString(expected.resolve(name)), Files.readString(out.resolve(name)), name);
            }
            Path single = dir.resolve("single");
            run(single, 1, 1_000);
            for (String name : names) {
                assertEquals(-1L, Files.mismatch(out.resolve(name), single.resolve(name)), name);
            }
        } finally {
            TestSupport.delete(dir);
        }
    }

    @Test
    void theFunnelAttributesEveryDropToItsStageAndReason() throws IOException {
        Path dir = TestSupport.tempDir();
        try {
            JsonValue summary = JsonValue.root(Json.parse(run(dir.resolve("out"), 2, 4).summaryJson()));
            List<JsonValue> offers = summary.field("offers").items();
            JsonValue card = offers.get(0);
            JsonValue gic = offers.get(1);
            JsonValue renewal = offers.get(2);

            assertEquals(List.of(6L, 4L, 3L, 2L, 4L, 0L, 1L, 0L), stageDrops(card));
            assertEquals(List.of(5L, 3L, 0L, 14L, 0L, 1L, 2L, 0L), stageDrops(gic));
            assertEquals(List.of(6L, 5L, 13L, 0L, 0L, 0L, 0L, 1L), stageDrops(renewal));
            assertEquals(7, card.field("audience").asLong());
            assertEquals(2, gic.field("audience").asLong());
            assertEquals(2, renewal.field("audience").asLong());

            JsonValue hard = card.field("stages").items().get(0).field("reasons");
            for (String reason : List.of("DECEASED", "DO_NOT_CONTACT", "BANKRUPTCY", "DELINQUENT", "KYC_INCOMPLETE",
                    "UNDER_MINIMUM_AGE")) {
                assertEquals(1, hard.field(reason).asLong(), reason);
            }
            JsonValue policy = card.field("stages").items().get(4).field("reasons");
            assertEquals(2, policy.field("COOL_OFF").asLong(), "one from the snapshot, one from contact history");
            assertEquals(1, policy.field("GLOBAL_CAP_30D").asLong());
            assertEquals(1, policy.field("CHANNEL_MIN_GAP").asLong());
            JsonValue holding = card.field("stages").items().get(2).field("reasons");
            assertEquals(2, holding.field("ALREADY_HOLDS").asLong(), "one held, one applied after the snapshot");
            assertEquals(1, holding.field("CONFLICTING_PRODUCT").asLong());

            JsonValue sms = card.field("channels").items().get(1);
            assertEquals("SMS", sms.field("channel").asString());
            assertEquals(4, sms.field("audience").asLong());
            assertEquals(1, sms.field("dropped").field("CHANNEL_CAP_30D").asLong());
            assertEquals(1, sms.field("dropped").field("ARBITRATION_LOST").asLong());

            assertEquals(1, gic.field("controlGroup").asLong());
            assertEquals("age >= 55", gic.field("eligibilityClauses").items().get(0).field("clause").asString());
            assertEquals(1, renewal.field("stages").items().get(7).field("reasons").field("AUDIENCE_CAP").asLong());

            JsonValue snapshot = summary.field("snapshot");
            assertEquals(27, snapshot.field("rows").asLong());
            assertEquals(1, snapshot.field("invalidRows").asLong());
            assertEquals("line 11: invalid province", snapshot.field("invalidRowSamples").items().get(0).asString());
            assertEquals(4, summary.field("contactHistory").field("events").asLong());
            assertEquals(12, summary.field("totals").field("contacts").asLong());
            assertEquals(RunManifest.sha256(Files.readString(golden("manifest.json"))),
                    summary.field("manifestSha256").asString());
        } finally {
            TestSupport.delete(dir);
        }
    }
}
