package dev.vineel.offers.application;

import dev.vineel.offers.domain.OutboxEvent;
import dev.vineel.offers.domain.OutboxStatus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Insertion-ordered outbox for unit tests. */
public class InMemoryOutboxRepository implements OutboxRepository {

    public final Map<UUID, OutboxEvent> events = new LinkedHashMap<>();

    @Override
    public void insert(OutboxEvent event) {
        boolean duplicateKey = events.values().stream()
                .anyMatch(e -> e.idempotencyKey().equals(event.idempotencyKey()));
        if (duplicateKey) {
            throw new IllegalStateException("duplicate idempotency key " + event.idempotencyKey());
        }
        events.put(event.eventId(), event);
    }

    @Override
    public Optional<OutboxEvent> find(UUID eventId) {
        return Optional.ofNullable(events.get(eventId));
    }

    @Override
    public List<OutboxEvent> findPending(int limit) {
        return events.values().stream().filter(e -> e.status() == OutboxStatus.PENDING).limit(limit).toList();
    }

    @Override
    public boolean update(OutboxEvent updated, OutboxStatus expectedStatus) {
        OutboxEvent stored = events.get(updated.eventId());
        if (stored == null || stored.status() != expectedStatus) {
            return false;
        }
        events.put(updated.eventId(), updated);
        return true;
    }
}
