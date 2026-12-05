package dev.vineel.offers.web;

import dev.vineel.offers.application.ETags;
import dev.vineel.offers.application.OfferDetails;
import dev.vineel.offers.application.OfferService;
import dev.vineel.offers.application.PublishResult;
import dev.vineel.offers.domain.ChannelRule;
import dev.vineel.offers.domain.ProductCatalog;
import dev.vineel.offers.web.dto.ChannelResponse;
import dev.vineel.offers.web.dto.OfferRequest;
import dev.vineel.offers.web.dto.OfferResponse;
import dev.vineel.offers.web.dto.OfferSummaryResponse;
import dev.vineel.offers.web.dto.OverlapResponse;
import dev.vineel.offers.web.dto.ProductResponse;
import dev.vineel.offers.web.dto.PublishResponse;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Offer authoring API used by the web app. The acting user comes from the
 * X-User header; in a real deployment it would come from the identity
 * provider's token.
 */
@RestController
@RequestMapping("/api/v1")
public class OfferController {

    static final String USER_HEADER = "X-User";

    private static final Logger log = LoggerFactory.getLogger(OfferController.class);

    private final OfferService offers;
    private final ProductCatalog catalog;

    public OfferController(OfferService offers, ProductCatalog catalog) {
        this.offers = offers;
        this.catalog = catalog;
    }

    @GetMapping("/products")
    public List<ProductResponse> products() {
        return catalog.all().stream().map(ProductResponse::from).toList();
    }

    /** Content limits per channel, for character counters in the message editor. */
    @GetMapping("/channels")
    public List<ChannelResponse> channels() {
        return ChannelRule.all().stream().map(ChannelResponse::from).toList();
    }

    @GetMapping("/offers")
    public List<OfferSummaryResponse> list() {
        return offers.list().stream().map(OfferSummaryResponse::from).toList();
    }

    @GetMapping("/offers/overlaps")
    public OverlapResponse overlaps(
            @RequestParam("productCode") String productCode,
            @RequestParam("startDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam("endDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(name = "excludeOfferId", required = false) UUID excludeOfferId) {
        return OverlapResponse.of(offers.overlaps(productCode, startDate, endDate, excludeOfferId).stream()
                .map(OfferSummaryResponse::from)
                .toList());
    }

    @PostMapping("/offers")
    public ResponseEntity<OfferResponse> create(@RequestHeader(USER_HEADER) String user,
                                                @Valid @RequestBody OfferRequest request) {
        OfferDetails details = offers.create(request.toDraft(), user);
        log.info("Offer created offerId={} user={}", details.offer().id(), details.version().editedBy());
        return ResponseEntity.created(URI.create("/api/v1/offers/" + details.offer().id()))
                .eTag(ETags.of(details.offer().currentVersion()))
                .body(OfferResponse.from(details));
    }

    @GetMapping("/offers/{id}")
    public ResponseEntity<OfferResponse> get(@PathVariable("id") UUID id) {
        return withETag(offers.get(id));
    }

    @PutMapping("/offers/{id}")
    public ResponseEntity<OfferResponse> update(@PathVariable("id") UUID id,
                                                @RequestHeader(USER_HEADER) String user,
                                                @RequestHeader(name = "If-Match", required = false) String ifMatch,
                                                @Valid @RequestBody OfferRequest request) {
        OfferDetails details = offers.update(id, request.toDraft(), user, ifMatch);
        log.info("Offer saved offerId={} version={} user={}", id, details.offer().currentVersion(), user);
        return withETag(details);
    }

    @PostMapping("/offers/{id}/submit")
    public ResponseEntity<OfferResponse> submit(@PathVariable("id") UUID id,
                                                @RequestHeader(USER_HEADER) String user) {
        OfferDetails details = offers.submit(id, user);
        log.info("Offer submitted for approval offerId={} version={} user={}", id, details.offer().currentVersion(), user);
        return withETag(details);
    }

    @PostMapping("/offers/{id}/approve")
    public ResponseEntity<OfferResponse> approve(@PathVariable("id") UUID id,
                                                 @RequestHeader(USER_HEADER) String user) {
        OfferDetails details = offers.approve(id, user);
        log.info("Offer approved offerId={} version={} approver={} hash={}", id,
                details.offer().currentVersion(), user, details.approval().contentHash());
        return withETag(details);
    }

    /**
     * Requires If-Match with the version being published. Returns 202: the
     * offer is PUBLISHING and becomes LIVE once the relay confirms delivery.
     */
    @PostMapping("/offers/{id}/publish")
    public ResponseEntity<PublishResponse> publish(@PathVariable("id") UUID id,
                                                   @RequestHeader(USER_HEADER) String user,
                                                   @RequestHeader(name = "If-Match", required = false) String ifMatch) {
        PublishResult result = offers.publish(id, ifMatch, user, MDC.get(RequestIds.MDC_KEY));
        log.info("Offer queued for publishing offerId={} version={} eventId={} user={}", id,
                result.offer().currentVersion(), result.event().eventId(), user);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .location(URI.create("/api/v1/offers/" + id))
                .eTag(ETags.of(result.offer().currentVersion()))
                .body(PublishResponse.from(result));
    }

    private static ResponseEntity<OfferResponse> withETag(OfferDetails details) {
        return ResponseEntity.ok()
                .eTag(ETags.of(details.offer().currentVersion()))
                .body(OfferResponse.from(details));
    }
}
