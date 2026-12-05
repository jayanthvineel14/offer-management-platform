package dev.vineel.offers.application;

import dev.vineel.offers.domain.Approval;
import dev.vineel.offers.domain.Offer;
import dev.vineel.offers.domain.OfferVersion;

/**
 * An offer with its current version and, if there is one, the approval of
 * that version. Approvals of older versions are never returned here.
 */
public record OfferDetails(Offer offer, OfferVersion version, Approval approval) {
}
