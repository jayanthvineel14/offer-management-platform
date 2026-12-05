package dev.vineel.offers.web;

import dev.vineel.offers.application.OutboxService;
import dev.vineel.offers.domain.OutboxEvent;
import dev.vineel.offers.web.dto.AckRequest;
import dev.vineel.offers.web.dto.FailureRequest;
import dev.vineel.offers.web.dto.OutboxEventResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Relay API used by sync-worker for published offers and audience deliveries. Not routed through the web app's proxy; in
 * production it would sit behind service-to-service authentication.
 */
@RestController
@RequestMapping("/internal/outbox")
public class OutboxController {

    private static final Logger log = LoggerFactory.getLogger(OutboxController.class);

    private final OutboxService outbox;

    public OutboxController(OutboxService outbox) {
        this.outbox = outbox;
    }

    @GetMapping
    public List<OutboxEventResponse> pending(@RequestParam(name = "limit", defaultValue = "10") int limit) {
        return outbox.pending(limit).stream().map(OutboxEventResponse::from).toList();
    }

    /** The body is optional; audience deliveries send the rows Marketing Cloud holds so they can be checked again. */
    @PostMapping("/{eventId}/ack")
    public OutboxEventResponse ack(@PathVariable("eventId") UUID eventId,
                                   @Valid @RequestBody(required = false) AckRequest request) {
        OutboxEvent event = outbox.acknowledge(eventId, request == null ? null : request.acceptedRows());
        log.info("Outbox event acknowledged eventId={} offerId={} version={}", eventId, event.offerId(), event.offerVersion());
        return OutboxEventResponse.from(event);
    }

    @PostMapping("/{eventId}/fail")
    public OutboxEventResponse fail(@PathVariable("eventId") UUID eventId, @Valid @RequestBody FailureRequest request) {
        OutboxEvent event = outbox.recordFailure(eventId, request.reason(), request.attempts(), request.permanentFailure());
        log.warn("Outbox delivery failed eventId={} offerId={} attempts={} status={} reason={}",
                eventId, event.offerId(), event.attempts(), event.status(), event.lastError());
        return OutboxEventResponse.from(event);
    }
}
