package dev.vineel.offers.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.vineel.offers.domain.decisioning.RunResult;
import dev.vineel.offers.web.dto.EngineSummary;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Parses the summary the decision engine writes for its golden dataset, which
 * the engine's own test pins byte for byte. Tests run from the module directory.
 */
class EngineSummaryContractTest {

    private static final Path SUMMARY = Path.of("../decision-engine/src/test/resources/golden/expected/summary.json");

    @Test
    void theEnginesSummaryMapsOntoARunResult() throws Exception {
        RunResult result = new ObjectMapper().readValue(Files.readString(SUMMARY), EngineSummary.class).toResult();
        assertEquals("golden-run", result.runId());
        assertEquals(64, result.manifestSha256().length());
        assertEquals(3, result.offers().size());
        RunResult.OfferResult card = result.offers().get(0);
        assertEquals(UUID.fromString("00000000-0000-4000-8000-00000000000a"), card.offerId());
        assertEquals(3, card.version());
        assertEquals(7, card.audience());
        assertEquals(5, result.files().size());
        RunResult.AudienceFile email = result.files().get(0);
        assertEquals("EMAIL", email.channel());
        assertEquals("audience-00000000-0000-4000-8000-00000000000a-EMAIL.csv", email.file());
        assertEquals(4, email.rows());
        assertEquals(1, result.controlGroupRows());
    }
}
