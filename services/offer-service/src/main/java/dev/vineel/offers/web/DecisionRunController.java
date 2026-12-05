package dev.vineel.offers.web;

import dev.vineel.offers.application.decisioning.DecisionRunDetails;
import dev.vineel.offers.application.decisioning.DecisionRunService;
import dev.vineel.offers.web.dto.DecisionRunRequest;
import dev.vineel.offers.web.dto.DecisionRunResponse;
import dev.vineel.offers.web.dto.DecisionRunSummaryResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

/** Decision runs as the web app sees them: request, inspect, release for delivery, cancel. */
@RestController
@RequestMapping("/api/v1/decision-runs")
public class DecisionRunController {

    private static final Logger log = LoggerFactory.getLogger(DecisionRunController.class);

    private final DecisionRunService runs;

    public DecisionRunController(DecisionRunService runs) {
        this.runs = runs;
    }

    @PostMapping
    public ResponseEntity<DecisionRunResponse> request(@RequestHeader(OfferController.USER_HEADER) String user,
                                                       @Valid @RequestBody DecisionRunRequest request) {
        DecisionRunDetails details = runs.request(request.offerIds(), request.sendDate(), request.campaignSalt(), user);
        log.info("Decision run requested runId={} offers={} sendDate={} user={}", details.run().id(),
                request.offerIds().size(), request.sendDate(), user);
        return ResponseEntity.created(URI.create("/api/v1/decision-runs/" + details.run().id()))
                .body(DecisionRunResponse.from(details));
    }

    @GetMapping
    public List<DecisionRunSummaryResponse> list(@RequestParam(name = "limit", defaultValue = "20") int limit) {
        return runs.list(limit).stream().map(DecisionRunSummaryResponse::from).toList();
    }

    @GetMapping("/{id}")
    public DecisionRunResponse get(@PathVariable("id") UUID id) {
        return DecisionRunResponse.from(runs.get(id));
    }

    /** 403 when drift needs a second person and the requester tries; 409 when a bound offer changed meanwhile. */
    @PostMapping("/{id}/approve-delivery")
    public DecisionRunResponse approveDelivery(@PathVariable("id") UUID id,
                                               @RequestHeader(OfferController.USER_HEADER) String user) {
        DecisionRunDetails details = runs.approveDelivery(id, user);
        log.info("Decision run released for delivery runId={} status={} approver={}", id, details.run().status(), user);
        return DecisionRunResponse.from(details);
    }

    @PostMapping("/{id}/cancel")
    public DecisionRunResponse cancel(@PathVariable("id") UUID id,
                                      @RequestHeader(OfferController.USER_HEADER) String user) {
        DecisionRunDetails details = runs.cancel(id, user);
        log.info("Decision run cancelled runId={} user={}", id, user);
        return DecisionRunResponse.from(details);
    }
}
