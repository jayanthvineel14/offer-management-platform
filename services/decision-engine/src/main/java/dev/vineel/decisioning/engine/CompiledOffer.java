package dev.vineel.decisioning.engine;

import dev.vineel.decisioning.manifest.OfferSpec;
import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.rules.EligibilityRule;

/** An offer prepared for evaluation: masks instead of code lists, a compiled rule, precomputed hash seeds. */
final class CompiledOffer {

    final int index;
    final OfferSpec spec;
    final int channelMask;
    final Channel[] channels;
    final long productMask;
    final long conflictMask;
    final long requiresMask;
    final EligibilityRule eligibility;
    /** Control group size in basis points of the holdout hash space. */
    final int controlBasisPoints;
    /** Mixed into the customer hash to rank customers when the audience cap applies. */
    final long rankSeed;
    final int[] personalization;

    CompiledOffer(int index, OfferSpec spec, long productMask, long conflictMask, long requiresMask,
                  EligibilityRule eligibility, long rankSeed, int[] personalization) {
        this.index = index;
        this.spec = spec;
        this.channels = spec.channels().toArray(new Channel[0]);
        int mask = 0;
        for (Channel c : channels) {
            mask |= c.bit();
        }
        this.channelMask = mask;
        this.productMask = productMask;
        this.conflictMask = conflictMask;
        this.requiresMask = requiresMask;
        this.eligibility = eligibility;
        this.controlBasisPoints = spec.controlGroupPercent() * 100;
        this.rankSeed = rankSeed;
        this.personalization = personalization;
    }
}
