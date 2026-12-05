package dev.vineel.offers.application.decisioning;

import dev.vineel.offers.domain.decisioning.ResponseEvent;
import dev.vineel.offers.domain.decisioning.ResponseType;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

/** List-backed response storage for unit tests. */
class InMemoryResponseRepository implements ResponseRepository {

    final List<ResponseEvent> events = new ArrayList<>();
    final Map<String, Revocation> revocations = new TreeMap<>();

    @Override
    public boolean exists(String eventId) {
        return events.stream().anyMatch(e -> e.eventId().equals(eventId));
    }

    @Override
    public void insert(ResponseEvent event, OffsetDateTime receivedAt) {
        events.add(event);
    }

    @Override
    public void revokeConsent(String customerKey, String channel, OffsetDateTime revokedAt, String eventId) {
        String key = customerKey + "|" + channel;
        Revocation existing = revocations.get(key);
        if (existing == null || existing.revokedAt().isBefore(revokedAt)) {
            revocations.put(key, new Revocation(customerKey, channel, revokedAt));
        }
    }

    @Override
    public List<HistoryRow> history(OffsetDateTime sentFrom, OffsetDateTime appliedFrom, OffsetDateTime until) {
        return events.stream()
                .filter(e -> e.occurredAt().isBefore(until))
                .filter(e -> (e.type() == ResponseType.SENT && !e.occurredAt().isBefore(sentFrom))
                        || (e.type() == ResponseType.APPLIED && !e.occurredAt().isBefore(appliedFrom)))
                .sorted(Comparator.comparing(ResponseEvent::customerKey).thenComparing(ResponseEvent::occurredAt)
                        .thenComparing(ResponseEvent::eventId))
                .map(e -> new HistoryRow(e.customerKey(), e.channel(), e.type(), e.occurredAt(), e.productCode()))
                .toList();
    }

    @Override
    public List<Revocation> revocations() {
        return List.copyOf(revocations.values());
    }

    @Override
    public List<ResponseCount> countsForRun(UUID runId) {
        Map<String, Long> counts = events.stream()
                .filter(e -> runId.equals(e.runId()))
                .collect(Collectors.groupingBy(e -> e.offerId() + "|" + e.channel() + "|" + e.type(),
                        LinkedHashMap::new, Collectors.counting()));
        List<ResponseCount> out = new ArrayList<>();
        counts.forEach((k, n) -> {
            String[] p = k.split("\\|");
            out.add(new ResponseCount(UUID.fromString(p[0]), p[1], ResponseType.valueOf(p[2]), n));
        });
        return out;
    }
}
