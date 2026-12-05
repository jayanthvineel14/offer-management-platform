package dev.vineel.offers.application;

import dev.vineel.offers.domain.OutboxEvent;
import dev.vineel.offers.domain.OutboxStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Storage for outbox events. */
public interface OutboxRepository {

    void insert(OutboxEvent event);

    Optional<OutboxEvent> find(UUID eventId);

    /** Pending events in insertion order. */
    List<OutboxEvent> findPending(int limit);

    /** Writes {@code updated} only if the stored event still has the expected status. */
    boolean update(OutboxEvent updated, OutboxStatus expectedStatus);
}
