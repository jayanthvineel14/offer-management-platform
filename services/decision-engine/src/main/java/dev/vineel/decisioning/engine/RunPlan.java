package dev.vineel.decisioning.engine;

import dev.vineel.decisioning.json.JsonException;
import dev.vineel.decisioning.manifest.ChannelPolicy;
import dev.vineel.decisioning.manifest.ManifestException;
import dev.vineel.decisioning.manifest.OfferSpec;
import dev.vineel.decisioning.manifest.RunManifest;
import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.model.Customer;
import dev.vineel.decisioning.model.ProductDictionary;
import dev.vineel.decisioning.model.Vocabulary;
import dev.vineel.decisioning.rules.EligibilityRule;
import dev.vineel.decisioning.rules.RuleCompiler;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * A manifest compiled for execution. Immutable after construction and shared
 * by all worker threads.
 */
final class RunPlan {

    /** Audience file columns for {@link RunManifest#PERSONALIZATION_FIELDS}, in the same order. */
    static final List<String> PERSONALIZATION_COLUMNS = List.of("language", "province", "segment", "tenure_months");

    final RunManifest manifest;
    final ProductDictionary products;
    final CompiledOffer[] offers;
    /** Offer indices sorted by priority (desc), value score (desc), offer id (asc). */
    final int[] arbitrationOrder;
    final int sendDay;
    final int coolOffDays;
    final int globalMax30d;
    final int[] minDaysBetween = new int[Channel.count()];
    final int[] max7d = new int[Channel.count()];
    final int[] max30d = new int[Channel.count()];
    final byte[] saltPrefix;

    private RunPlan(RunManifest manifest, ProductDictionary products, CompiledOffer[] offers) {
        this.manifest = manifest;
        this.products = products;
        this.offers = offers;
        this.sendDay = (int) manifest.sendDate().toEpochDay();
        this.coolOffDays = manifest.contactPolicy().coolOffDays();
        this.globalMax30d = manifest.contactPolicy().globalMax30d();
        for (int ch = 0; ch < Channel.count(); ch++) {
            ChannelPolicy p = manifest.contactPolicy().channel(Channel.byOrdinal(ch));
            minDaysBetween[ch] = p.minDaysBetween();
            max7d[ch] = p.max7d();
            max30d[ch] = p.max30d();
        }
        this.saltPrefix = (manifest.campaignSalt() + ":").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        List<CompiledOffer> ranked = new ArrayList<>(List.of(offers));
        ranked.sort(Comparator
                .comparingInt((CompiledOffer o) -> -o.spec.priority())
                .thenComparing((CompiledOffer o) -> o.spec.valueScore(), Comparator.reverseOrder())
                .thenComparing(o -> o.spec.offerId()));
        this.arbitrationOrder = ranked.stream().mapToInt(o -> o.index).toArray();
    }

    static RunPlan compile(RunManifest manifest) {
        ProductDictionary products = new ProductDictionary();
        RuleCompiler compiler = new RuleCompiler(products);
        List<String> problems = new ArrayList<>();
        CompiledOffer[] offers = new CompiledOffer[manifest.offers().size()];
        for (int i = 0; i < offers.length; i++) {
            OfferSpec spec = manifest.offers().get(i);
            try {
                long product = products.maskFor(spec.productCode());
                long conflicts = products.maskFor(spec.excludeIfHolds());
                long requires = products.maskFor(spec.requiresAnyOf());
                EligibilityRule rule = compiler.compile(spec.eligibility());
                int[] personalization = spec.personalization().stream()
                        .mapToInt(RunManifest.PERSONALIZATION_FIELDS::indexOf)
                        .toArray();
                long rankSeed = Hashing.sha256Prefix(manifest.campaignSalt() + ":" + spec.offerId());
                offers[i] = new CompiledOffer(i, spec, product, conflicts, requires, rule, rankSeed, personalization);
            } catch (JsonException | IllegalArgumentException e) {
                problems.add(e.getMessage());
            }
        }
        if (!problems.isEmpty()) {
            throw new ManifestException(problems);
        }
        products.freeze();
        return new RunPlan(manifest, products, offers);
    }

    /** The minimum age for an offer in the customer's province. */
    int minimumAge(CompiledOffer offer, Customer c) {
        int min = offer.spec.minimumAge();
        return offer.spec.ageOfMajority() ? Math.max(min, Vocabulary.ageOfMajority(c.province)) : min;
    }

    static String personalizationValue(Customer c, int field) {
        return switch (field) {
            case 0 -> c.language;
            case 1 -> c.province;
            case 2 -> c.segment;
            default -> Integer.toString(c.tenureMonths);
        };
    }
}
