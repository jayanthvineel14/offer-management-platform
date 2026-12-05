package dev.vineel.offers.web.dto;

import dev.vineel.offers.application.decisioning.ResponseService;
import dev.vineel.offers.domain.decisioning.ResponseType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Body of POST /internal/responses. Field rules are checked by the service so errors name the event index. */
public record ResponseBatchRequest(@NotNull @Size(min = 1, max = 1000) List<@NotNull @Valid Event> events) {

    public record Event(String eventId, String customerKey, String channel, ResponseType type, OffsetDateTime occurredAt,
                        UUID offerId, UUID runId) {
    }

    public List<ResponseService.Incoming> toIncoming() {
        return events.stream()
                .map(e -> new ResponseService.Incoming(e.eventId(), e.customerKey(), e.channel(), e.type(),
                        e.occurredAt(), e.offerId(), e.runId()))
                .toList();
    }
}
