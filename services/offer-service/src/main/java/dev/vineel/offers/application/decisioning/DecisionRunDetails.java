package dev.vineel.offers.application.decisioning;

import dev.vineel.offers.domain.decisioning.DecisionRun;
import dev.vineel.offers.domain.decisioning.RunAudience;

import java.util.List;
import java.util.UUID;

/** A run with the offers it is bound to, its audiences and the responses reported so far. */
public record DecisionRunDetails(DecisionRun run, List<OfferView> offers, List<RunAudience> audiences,
                                 List<ResponseRepository.ResponseCount> responses) {

    public record OfferView(UUID offerId, int version, String contentHash, String name, String productCode,
                            List<String> channels) {
    }
}
