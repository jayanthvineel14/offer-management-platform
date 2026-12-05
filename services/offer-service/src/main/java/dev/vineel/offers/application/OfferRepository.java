package dev.vineel.offers.application;

import dev.vineel.offers.domain.Approval;
import dev.vineel.offers.domain.Offer;
import dev.vineel.offers.domain.OfferStatus;
import dev.vineel.offers.domain.OfferSummary;
import dev.vineel.offers.domain.OfferVersion;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Storage for offers, their immutable versions and approvals. */
public interface OfferRepository {

    void insert(Offer offer);

    Optional<Offer> find(UUID id);

    /**
     * Compare-and-set update: writes {@code updated} only if the stored row
     * still has the expected version and status. Returns false if another
     * request changed the offer first.
     */
    boolean update(Offer updated, int expectedVersion, OfferStatus expectedStatus);

    void insertVersion(OfferVersion version);

    Optional<OfferVersion> findVersion(UUID offerId, int version);

    void insertApproval(Approval approval);

    Optional<Approval> findApproval(UUID offerId, int version);

    /** Current versions of all offers, most recently updated first. */
    List<OfferSummary> findSummaries();

    /** Current versions of offers for one product. */
    List<OfferSummary> findSummariesByProduct(String productCode);
}
