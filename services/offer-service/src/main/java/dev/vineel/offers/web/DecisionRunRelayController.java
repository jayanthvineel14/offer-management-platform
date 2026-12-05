package dev.vineel.offers.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.vineel.offers.application.ValidationException;
import dev.vineel.offers.application.decisioning.DecisionRunDetails;
import dev.vineel.offers.application.decisioning.DecisionRunService;
import dev.vineel.offers.domain.Violation;
import dev.vineel.offers.domain.decisioning.DecisionRun;
import dev.vineel.offers.domain.decisioning.RunResult;
import dev.vineel.offers.web.dto.DecisionRunResponse;
import dev.vineel.offers.web.dto.EngineSummary;
import dev.vineel.offers.web.dto.RunFailureRequest;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * API used by the decision engine. Like the outbox relay API it is not routed
 * through the web app's proxy and would sit behind service authentication.
 */
@RestController
@RequestMapping("/internal/decision-runs")
public class DecisionRunRelayController {

    private static final Logger log = LoggerFactory.getLogger(DecisionRunRelayController.class);
    private static final MediaType CSV = MediaType.parseMediaType("text/csv;charset=UTF-8");

    private final DecisionRunService runs;
    private final ObjectMapper json;

    public DecisionRunRelayController(DecisionRunService runs, ObjectMapper json) {
        this.runs = runs;
        this.json = json;
    }

    /** 200 with the run id, or 204 when no run is waiting. */
    @PostMapping("/claim")
    public ResponseEntity<Map<String, String>> claim() {
        Optional<DecisionRun> run = runs.claim();
        if (run.isEmpty()) {
            return ResponseEntity.noContent().build();
        }
        log.info("Decision run claimed runId={}", run.get().id());
        return ResponseEntity.ok(Map.of("runId", run.get().id().toString()));
    }

    /** The manifest byte for byte as stored; the engine hashes it and echoes the hash in its result. */
    @GetMapping("/{id}/manifest")
    public ResponseEntity<String> manifest(@PathVariable("id") UUID id) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(runs.manifest(id));
    }

    @GetMapping("/{id}/history")
    public ResponseEntity<String> history(@PathVariable("id") UUID id) {
        return ResponseEntity.ok().contentType(CSV).body(runs.contactHistory(id));
    }

    /** Takes the engine's summary.json as sent; the stored copy is what the web app shows. */
    @PostMapping("/{id}/result")
    public DecisionRunResponse result(@PathVariable("id") UUID id, @RequestBody String summaryJson) {
        RunResult result;
        try {
            result = json.readValue(summaryJson, EngineSummary.class).toResult();
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new ValidationException(List.of(new Violation("summary", "is not a valid run summary: " + e.getMessage())));
        }
        DecisionRunDetails details = runs.complete(id, result, summaryJson);
        log.info("Decision run result recorded runId={} status={} audiences={}", id, details.run().status(),
                details.audiences().size());
        return DecisionRunResponse.from(details);
    }

    @PostMapping("/{id}/fail")
    public DecisionRunResponse fail(@PathVariable("id") UUID id, @Valid @RequestBody RunFailureRequest request) {
        DecisionRun run = runs.fail(id, request.reason());
        log.warn("Decision run failed runId={} reason={}", id, run.failureReason());
        return DecisionRunResponse.from(runs.get(id));
    }
}
