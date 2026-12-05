package dev.vineel.offers.config;

import dev.vineel.offers.application.OfferRepository;
import dev.vineel.offers.application.OfferService;
import dev.vineel.offers.application.OutboxRepository;
import dev.vineel.offers.application.TransactionRunner;
import dev.vineel.offers.domain.OfferValidator;
import dev.vineel.offers.domain.ProductCatalog;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;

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
}
