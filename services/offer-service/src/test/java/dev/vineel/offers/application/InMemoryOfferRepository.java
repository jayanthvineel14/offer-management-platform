package dev.vineel.offers.application;

import dev.vineel.offers.domain.Approval;
import dev.vineel.offers.domain.Offer;
import dev.vineel.offers.domain.OfferStatus;
import dev.vineel.offers.domain.OfferSummary;
import dev.vineel.offers.domain.OfferVersion;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Map-backed repository for unit tests. */
public class InMemoryOfferRepository implements OfferRepository {

    public final Map<UUID, Offer> offers = new HashMap<>();
    public final Map<String, OfferVersion> versions = new HashMap<>();
    final Map<String, Approval> approvals = new HashMap<>();

    private static String key(UUID id, int version) {
        return id + ":" + version;
    }

    @Override
    public void insert(Offer offer) {
        offers.put(offer.id(), offer);
    }

    @Override
    public Optional<Offer> find(UUID id) {
        return Optional.ofNullable(offers.get(id));
    }

    @Override
    public boolean update(Offer updated, int expectedVersion, OfferStatus expectedStatus) {
        Offer stored = offers.get(updated.id());
        if (stored == null || stored.currentVersion() != expectedVersion || stored.status() != expectedStatus) {
            return false;
        }
        offers.put(updated.id(), updated);
        return true;
    }

    @Override
    public void insertVersion(OfferVersion version) {
        if (versions.putIfAbsent(key(version.offerId(), version.version()), version) != null) {
            throw new IllegalStateException("duplicate version");
        }
    }

    @Override
    public Optional<OfferVersion> findVersion(UUID offerId, int version) {
        return Optional.ofNullable(versions.get(key(offerId, version)));
    }

    @Override
    public void insertApproval(Approval approval) {
        approvals.put(key(approval.offerId(), approval.version()), approval);
    }

    @Override
    public Optional<Approval> findApproval(UUID offerId, int version) {
        return Optional.ofNullable(approvals.get(key(offerId, version)));
    }

    @Override
    public List<OfferSummary> findSummaries() {
        return offers.values().stream()
                .map(this::summary)
                .sorted(Comparator.comparing(OfferSummary::updatedAt).reversed())
                .toList();
    }

    @Override
    public List<OfferSummary> findSummariesByProduct(String productCode) {
        return findSummaries().stream().filter(s -> s.productCode().equals(productCode)).toList();
    }

    private OfferSummary summary(Offer o) {
        OfferVersion v = versions.get(key(o.id(), o.currentVersion()));
        return new OfferSummary(o.id(), v.draft().content().name(), v.draft().content().productCode(),
                v.draft().content().startDate(), v.draft().content().endDate(), o.status(), o.currentVersion(), o.updatedAt());
    }
}
