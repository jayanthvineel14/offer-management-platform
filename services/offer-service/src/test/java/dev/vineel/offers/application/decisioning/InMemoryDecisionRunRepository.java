package dev.vineel.offers.application.decisioning;

import dev.vineel.offers.domain.decisioning.AudienceStatus;
import dev.vineel.offers.domain.decisioning.DecisionRun;
import dev.vineel.offers.domain.decisioning.DecisionRunStatus;
import dev.vineel.offers.domain.decisioning.RunAudience;
import dev.vineel.offers.domain.decisioning.RunOffer;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Map-backed run storage for unit tests. */
class InMemoryDecisionRunRepository implements DecisionRunRepository {

    final Map<UUID, DecisionRun> runs = new LinkedHashMap<>();
    final List<RunOffer> offers = new ArrayList<>();
    final List<RunAudience> audiences = new ArrayList<>();

    @Override
    public void insert(DecisionRun run) {
        runs.put(run.id(), run);
    }

    @Override
    public void insertOffers(List<RunOffer> list) {
        offers.addAll(list);
    }

    @Override
    public Optional<DecisionRun> find(UUID id) {
        return Optional.ofNullable(runs.get(id));
    }

    @Override
    public List<DecisionRun> findRecent(int limit) {
        return runs.values().stream()
                .sorted(Comparator.comparing(DecisionRun::requestedAt).reversed())
                .limit(limit)
                .toList();
    }

    @Override
    public List<RunOffer> findOffers(UUID runId) {
        return offers.stream().filter(o -> o.runId().equals(runId))
                .sorted(Comparator.comparing(o -> o.offerId().toString()))
                .toList();
    }

    @Override
    public Optional<DecisionRun> findClaimable(OffsetDateTime claimedBefore) {
        return runs.values().stream()
                .filter(r -> r.status() == DecisionRunStatus.REQUESTED
                        || (r.status() == DecisionRunStatus.RUNNING && r.claimedAt().isBefore(claimedBefore)))
                .min(Comparator.comparing(DecisionRun::requestedAt));
    }

    @Override
    public boolean claim(UUID id, DecisionRunStatus expectedStatus, OffsetDateTime expectedClaimedAt, OffsetDateTime now) {
        DecisionRun run = runs.get(id);
        if (run == null || run.status() != expectedStatus || !Objects.equals(run.claimedAt(), expectedClaimedAt)) {
            return false;
        }
        runs.put(id, run.claimed(now));
        return true;
    }

    @Override
    public boolean update(DecisionRun updated, DecisionRunStatus expectedStatus) {
        DecisionRun run = runs.get(updated.id());
        if (run == null || run.status() != expectedStatus) {
            return false;
        }
        runs.put(updated.id(), updated);
        return true;
    }

    @Override
    public void insertAudiences(List<RunAudience> list) {
        audiences.addAll(list);
    }

    @Override
    public List<RunAudience> findAudiences(UUID runId) {
        return audiences.stream().filter(a -> a.runId().equals(runId))
                .sorted(Comparator.comparing((RunAudience a) -> a.offerId().toString()).thenComparing(RunAudience::channel))
                .toList();
    }

    @Override
    public Optional<RunAudience> findAudienceByEvent(UUID eventId) {
        return audiences.stream().filter(a -> eventId.equals(a.eventId())).findFirst();
    }

    @Override
    public boolean updateAudience(RunAudience updated, AudienceStatus expectedStatus) {
        for (int i = 0; i < audiences.size(); i++) {
            RunAudience a = audiences.get(i);
            if (a.runId().equals(updated.runId()) && a.offerId().equals(updated.offerId())
                    && a.channel().equals(updated.channel())) {
                if (a.status() != expectedStatus) {
                    return false;
                }
                audiences.set(i, updated);
                return true;
            }
        }
        return false;
    }

    @Override
    public Optional<Long> lastDeliveredRowCount(UUID offerId, String channel, UUID excludingRunId) {
        return audiences.stream()
                .filter(a -> a.offerId().equals(offerId) && a.channel().equals(channel)
                        && a.status() == AudienceStatus.DELIVERED && !a.runId().equals(excludingRunId))
                .max(Comparator.comparing(a -> runs.get(a.runId()).requestedAt()))
                .map(RunAudience::rowCount);
    }
}
