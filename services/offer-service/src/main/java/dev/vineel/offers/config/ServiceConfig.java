package dev.vineel.offers.config;

import dev.vineel.offers.application.OfferRepository;
import dev.vineel.offers.application.OfferService;
import dev.vineel.offers.application.OutboxRepository;
import dev.vineel.offers.application.OutboxService;
import dev.vineel.offers.application.TransactionRunner;
import dev.vineel.offers.application.decisioning.DecisionRunRepository;
import dev.vineel.offers.application.decisioning.DecisionRunService;
import dev.vineel.offers.application.decisioning.DecisioningSettings;
import dev.vineel.offers.application.decisioning.ResponseRepository;
import dev.vineel.offers.application.decisioning.ResponseService;
import dev.vineel.offers.domain.OfferValidator;
import dev.vineel.offers.domain.ProductCatalog;
import dev.vineel.offers.domain.decisioning.ContactPolicy;
import dev.vineel.offers.domain.decisioning.GuardrailEvaluator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;

/** Wires the framework-free application service into Spring. */
@Configuration
public class ServiceConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    public ProductCatalog productCatalog() {
        return ProductCatalog.defaultCatalog();
    }

    @Bean
    public TransactionRunner transactionRunner(PlatformTransactionManager transactionManager) {
        return new SpringTransactionRunner(transactionManager);
    }

    @Bean
    public OfferService offerService(OfferRepository offerRepository,
                                     OutboxRepository outboxRepository,
                                     TransactionRunner transactionRunner,
                                     Clock clock,
                                     ProductCatalog productCatalog,
                                     @Value("${offers.outbox.max-attempts:5}") int maxDeliveryAttempts) {
        return new OfferService(offerRepository, outboxRepository, transactionRunner, clock,
                new OfferValidator(productCatalog), maxDeliveryAttempts);
    }

    /**
     * Guardrail and lease settings. Values are read as text and parsed here so
     * the formats are explicit: a percentage, a whole number, an ISO-8601
     * duration and a comma-separated list of seed contact keys.
     */
    @Bean
    public DecisioningSettings decisioningSettings(
            @Value("${offers.decisioning.drift-threshold-percent:20}") String driftThresholdPercent,
            @Value("${offers.decisioning.max-audience-per-offer:2000000}") String maxAudiencePerOffer,
            @Value("${offers.decisioning.claim-lease:PT30M}") String claimLease,
            @Value("${offers.delivery.seed-keys:}") String seedKeys) {
        return new DecisioningSettings(
                new GuardrailEvaluator.Settings(new BigDecimal(driftThresholdPercent.trim()),
                        Long.parseLong(maxAudiencePerOffer.trim()),
                        Arrays.stream(seedKeys.split(",")).map(String::trim).filter(k -> !k.isEmpty()).toList()),
                ContactPolicy.defaults(),
                Duration.parse(claimLease.trim()));
    }

    @Bean
    public DecisionRunService decisionRunService(DecisionRunRepository runRepository,
                                                 OfferRepository offerRepository,
                                                 OutboxRepository outboxRepository,
                                                 ResponseRepository responseRepository,
                                                 TransactionRunner transactionRunner,
                                                 Clock clock,
                                                 ProductCatalog productCatalog,
                                                 DecisioningSettings settings,
                                                 @Value("${offers.outbox.max-attempts:5}") int maxDeliveryAttempts) {
        return new DecisionRunService(runRepository, offerRepository, outboxRepository, responseRepository,
                transactionRunner, clock, productCatalog, settings, maxDeliveryAttempts);
    }

    @Bean
    public ResponseService responseService(ResponseRepository responseRepository, OfferRepository offerRepository,
                                           TransactionRunner transactionRunner, Clock clock) {
        return new ResponseService(responseRepository, offerRepository, transactionRunner, clock);
    }

    @Bean
    public OutboxService outboxService(OutboxRepository outboxRepository, OfferService offerService,
                                       DecisionRunService decisionRunService) {
        return new OutboxService(outboxRepository, offerService, decisionRunService);
    }
}
