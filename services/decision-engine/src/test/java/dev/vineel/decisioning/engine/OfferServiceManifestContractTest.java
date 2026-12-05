package dev.vineel.decisioning.engine;

import dev.vineel.decisioning.TestSupport;
import dev.vineel.decisioning.json.Json;
import dev.vineel.decisioning.json.JsonValue;
import dev.vineel.decisioning.manifest.RunManifest;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the manifest offer-service writes (pinned by its ManifestWriterTest) so
 * a format change on either side is caught by a test, not in production.
 */
class OfferServiceManifestContractTest {

    private static final String RENEWAL = "00000000-0000-4000-8000-0000000000c2";
    private static final String CARD = "00000000-0000-4000-8000-0000000000c1";

    @Test
    void theEngineRunsTheManifestOfferServiceWrites() throws Exception {
        String text = Files.readString(TestSupport.resource("contract/offer-service-manifest.json"));
        RunManifest manifest = RunManifest.parse(text);
        assertEquals("0f0e0d0c-0b0a-4909-8807-060504030201", manifest.runId());
        assertEquals(List.of(CARD, RENEWAL), manifest.offers().stream().map(o -> o.offerId()).toList());
        assertEquals(List.of("MTG"), manifest.offers().get(1).requiresAnyOf());

        Path dir = TestSupport.tempDir();
        try {
            DecisionEngine.Outcome outcome = DecisionEngine.run(manifest, TestSupport.resource("golden/customers.csv"), null,
                    dir.resolve("out"), new DecisionEngine.Options(2, 5, 1));
            JsonValue summary = JsonValue.root(Json.parse(outcome.summaryJson()));
            assertEquals(RunManifest.sha256(text), summary.field("manifestSha256").asString());

            Set<String> mortgageHolders = Set.of(TestSupport.key(0x13), TestSupport.key(0x14), TestSupport.key(0x15));
            Set<String> renewal = Files.readAllLines(dir.resolve("out").resolve("audience-" + RENEWAL + "-EMAIL.csv"))
                    .stream().skip(1).map(row -> row.split(",")[0]).collect(Collectors.toSet());
            assertEquals(2, renewal.size(), "the renewal's audience cap is 2");
            assertTrue(mortgageHolders.containsAll(renewal), "only mortgage holders qualify for a renewal");
            assertTrue(Files.readAllLines(dir.resolve("out").resolve("audience-" + CARD + "-SMS.csv")).size() > 1);
        } finally {
            TestSupport.delete(dir);
        }
    }
}
