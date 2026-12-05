package dev.vineel.offers.application.decisioning;

import dev.vineel.offers.domain.decisioning.AudienceStatus;
import dev.vineel.offers.domain.decisioning.DecisionRun;
import dev.vineel.offers.domain.decisioning.DecisionRunStatus;
import dev.vineel.offers.domain.decisioning.RunAudience;
import dev.vineel.offers.domain.decisioning.RunOffer;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Storage for decision runs, the offer versions they are bound to and their audiences. */
public interface DecisionRunRepository {

    void insert(DecisionRun run);

    void insertOffers(List<RunOffer> offers);

    Optional<DecisionRun> find(UUID id);

    /** Most recently requested first. */
    List<DecisionRun> findRecent(int limit);

    List<RunOffer> findOffers(UUID runId);

    /** The oldest run that is REQUESTED, or RUNNING with a claim taken before {@code claimedBefore}. */
    Optional<DecisionRun> findClaimable(OffsetDateTime claimedBefore);

    /**
     * Claims a run for the engine. Compare-and-set on status and on the
     * previous claim time, so two engines cannot claim the same run.
     */
    boolean claim(UUID id, DecisionRunStatus expectedStatus, OffsetDateTime expectedClaimedAt, OffsetDateTime now);

    /** Compare-and-set update of everything but the claim. */
    boolean update(DecisionRun updated, DecisionRunStatus expectedStatus);

    void insertAudiences(List<RunAudience> audiences);

    /** Ordered by offer id, then channel. */
    List<RunAudience> findAudiences(UUID runId);

    Optional<RunAudience> findAudienceByEvent(UUID eventId);

    boolean updateAudience(RunAudience updated, AudienceStatus expectedStatus);

    /** Size of the most recent delivered audience for this offer and channel, from another run. */
    Optional<Long> lastDeliveredRowCount(UUID offerId, String channel, UUID excludingRunId);
}
