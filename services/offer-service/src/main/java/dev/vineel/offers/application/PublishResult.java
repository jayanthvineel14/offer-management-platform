package dev.vineel.offers.application;

import dev.vineel.offers.domain.Offer;
import dev.vineel.offers.domain.OutboxEvent;

/** Outcome of a successful publish request. */
public record PublishResult(Offer offer, OutboxEvent event) {
}
