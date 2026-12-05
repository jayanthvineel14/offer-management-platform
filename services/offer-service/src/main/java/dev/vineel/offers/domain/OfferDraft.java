package dev.vineel.offers.domain;

/**
 * Everything an approver signs off on: the offer content and its audience.
 * The SHA-256 of its canonical JSON is what an approval is bound to.
 */
public record OfferDraft(OfferContent content, Audience audience) {
}
