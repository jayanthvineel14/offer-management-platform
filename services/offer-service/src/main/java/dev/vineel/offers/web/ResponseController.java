package dev.vineel.offers.web;

import dev.vineel.offers.application.decisioning.ResponseService;
import dev.vineel.offers.web.dto.ResponseBatchRequest;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Response events from the delivery platform (sends, opens, clicks, applications, unsubscribes). */
@RestController
@RequestMapping("/internal/responses")
public class ResponseController {

    private static final Logger log = LoggerFactory.getLogger(ResponseController.class);

    private final ResponseService responses;

    public ResponseController(ResponseService responses) {
        this.responses = responses;
    }

    @PostMapping
    public ResponseService.IngestResult ingest(@Valid @RequestBody ResponseBatchRequest request) {
        ResponseService.IngestResult result = responses.ingest(request.toIncoming());
        log.info("Response events received accepted={} duplicates={}", result.accepted(), result.duplicates());
        return result;
    }
}
