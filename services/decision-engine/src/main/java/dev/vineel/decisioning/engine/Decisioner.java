package dev.vineel.decisioning.engine;

import dev.vineel.decisioning.history.ContactHistory;
import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.model.Customer;
import dev.vineel.decisioning.snapshot.CustomerParser;
import dev.vineel.decisioning.snapshot.InvalidRowException;

import java.security.MessageDigest;

/**
 * Takes each customer through the decision stages for every offer, then
 * arbitrates between the offers that survived. One instance per worker
 * thread; the shared {@link RunPlan} is read-only.
 *
 * <p>For each offer the stages run in a fixed order and the first failing
 * check is recorded: hard exclusions, channel consent, product holdings,
 * eligibility rules, contact policy, control-group holdout. Channel-level
 * checks (consent, per-channel frequency) remove single channels; the offer
 * is dropped only when none of its channels is left.
 */
final class Decisioner {

    private final RunPlan plan;
    private final CustomerParser parser;
    private final ContactHistory history;
    private final Customer customer = new Customer();
    private final MessageDigest digest = Hashing.sha256();
    private final byte[] keyBytes = new byte[32];
    private final int[] candidates;
    private final int[] clauseCounts;

    Decisioner(RunPlan plan, ContactHistory history) {
        this.plan = plan;
        this.history = history;
        this.parser = new CustomerParser(plan.products);
        this.candidates = new int[plan.offers.length];
        this.clauseCounts = new int[plan.offers.length];
        for (int i = 0; i < plan.offers.length; i++) {
            clauseCounts[i] = plan.offers[i].eligibility.clauseCount();
        }
    }

    ChunkResult process(String[] lines, int count, long firstLineNumber) {
        ChunkResult out = new ChunkResult(new FunnelCounts(plan.offers.length, clauseCounts), plan.offers.length);
        for (int i = 0; i < count; i++) {
            try {
                parser.parse(lines[i], customer);
            } catch (InvalidRowException e) {
                out.invalid(firstLineNumber + i, e.getMessage());
                continue;
            }
            out.rows++;
            history.applyTo(customer);
            decide(customer, out);
        }
        return out;
    }

    void decide(Customer c, ChunkResult out) {
        FunnelCounts f = out.funnel;
        CompiledOffer[] offers = plan.offers;
        ReasonCode exclusion = hardExclusion(c);
        int contacts30d = c.totalContacts30d();
        long hash = 0;
        boolean hashed = false;

        for (int i = 0; i < offers.length; i++) {
            CompiledOffer o = offers[i];
            candidates[i] = 0;
            f.evaluated[i]++;
            if (exclusion != null) {
                f.dropped[i][exclusion.ordinal()]++;
                continue;
            }
            if (c.age < plan.minimumAge(o, c)) {
                f.dropped[i][ReasonCode.UNDER_MINIMUM_AGE.ordinal()]++;
                continue;
            }

            int channels = o.channelMask & c.consentMask;
            dropChannels(f, i, o.channelMask & ~c.consentMask, ReasonCode.NO_CONSENT);
            if (channels == 0) {
                f.dropped[i][ReasonCode.NO_CONSENT.ordinal()]++;
                continue;
            }

            if ((c.holdings & o.productMask) != 0) {
                f.dropped[i][ReasonCode.ALREADY_HOLDS.ordinal()]++;
                continue;
            }
            if ((c.holdings & o.conflictMask) != 0) {
                f.dropped[i][ReasonCode.CONFLICTING_PRODUCT.ordinal()]++;
                continue;
            }
            if (o.requiresMask != 0 && (c.holdings & o.requiresMask) == 0) {
                f.dropped[i][ReasonCode.MISSING_REQUIRED_PRODUCT.ordinal()]++;
                continue;
            }

            int clause = o.eligibility.firstFailingClause(c);
            if (clause >= 0) {
                f.dropped[i][ReasonCode.INELIGIBLE.ordinal()]++;
                f.clauseFailures[i][clause]++;
                continue;
            }

            if (c.lastOfferDate != Customer.NO_DATE && plan.sendDay - c.lastOfferDate < plan.coolOffDays) {
                f.dropped[i][ReasonCode.COOL_OFF.ordinal()]++;
                continue;
            }
            if (contacts30d >= plan.globalMax30d) {
                f.dropped[i][ReasonCode.GLOBAL_CAP_30D.ordinal()]++;
                continue;
            }
            ReasonCode firstChannelReason = null;
            for (Channel ch : o.channels) {
                if ((channels & ch.bit()) == 0) {
                    continue;
                }
                ReasonCode reason = channelPolicy(c, ch.ordinal());
                if (reason != null) {
                    channels &= ~ch.bit();
                    f.channelDropped[i][ch.ordinal()][reason.ordinal()]++;
                    if (firstChannelReason == null) {
                        firstChannelReason = reason;
                    }
                }
            }
            if (channels == 0) {
                f.dropped[i][firstChannelReason.ordinal()]++;
                continue;
            }

            if (o.controlBasisPoints > 0) {
                if (!hashed) {
                    hash = customerHash(c.key);
                    hashed = true;
                }
                if (Long.remainderUnsigned(hash, 10_000) < o.controlBasisPoints) {
                    f.dropped[i][ReasonCode.CONTROL_GROUP.ordinal()]++;
                    out.control.append(c.key).append(',').append(o.spec.offerId()).append('\n');
                    out.controlRows++;
                    continue;
                }
            }
            candidates[i] = channels;
        }

        arbitrate(c, out, contacts30d, hash, hashed);
    }

    /**
     * Assigns offers in rank order: at most one offer per channel, at most
     * {@code maxOffersPerCustomer} offers, and no more contacts than the
     * global 30-day cap still allows.
     */
    private void arbitrate(Customer c, ChunkResult out, int contacts30d, long hash, boolean hashKnown) {
        FunnelCounts f = out.funnel;
        int usedChannels = 0;
        int offersTaken = 0;
        int budget = plan.globalMax30d - contacts30d;
        int maxOffers = plan.manifest.maxOffersPerCustomer();
        for (int index : plan.arbitrationOrder) {
            int channels = candidates[index];
            if (channels == 0) {
                continue;
            }
            CompiledOffer o = plan.offers[index];
            int assigned = 0;
            if (offersTaken < maxOffers) {
                for (Channel ch : o.channels) {
                    int bit = ch.bit();
                    if ((channels & bit) != 0 && (usedChannels & bit) == 0 && budget > 0) {
                        assigned |= bit;
                        usedChannels |= bit;
                        budget--;
                    }
                }
            }
            dropChannels(f, index, channels & ~assigned, ReasonCode.ARBITRATION_LOST);
            if (assigned == 0) {
                f.dropped[index][ReasonCode.ARBITRATION_LOST.ordinal()]++;
                continue;
            }
            offersTaken++;
            f.won[index]++;
            for (Channel ch : o.channels) {
                if ((assigned & ch.bit()) != 0) {
                    f.assigned[index][ch.ordinal()]++;
                }
            }
            if (!hashKnown) {
                hash = customerHash(c.key);
                hashKnown = true;
            }
            ChunkResult.Assignments a = out.assignmentsFor(index);
            a.add(Hashing.mix64(hash ^ o.rankSeed), assigned);
            a.rows.append(c.key);
            for (int field : o.personalization) {
                a.rows.append(',').append(RunPlan.personalizationValue(c, field));
            }
            a.rows.append('\n');
        }
    }

    private static ReasonCode hardExclusion(Customer c) {
        if (c.deceased) {
            return ReasonCode.DECEASED;
        }
        if (c.doNotContact) {
            return ReasonCode.DO_NOT_CONTACT;
        }
        if (c.bankrupt) {
            return ReasonCode.BANKRUPTCY;
        }
        if (c.delinquent) {
            return ReasonCode.DELINQUENT;
        }
        if (!"COMPLETE".equals(c.kycStatus)) {
            return ReasonCode.KYC_INCOMPLETE;
        }
        return null;
    }

    private ReasonCode channelPolicy(Customer c, int ch) {
        int last = c.lastContact[ch];
        if (last != Customer.NO_DATE && plan.sendDay - last < plan.minDaysBetween[ch]) {
            return ReasonCode.CHANNEL_MIN_GAP;
        }
        if (c.contacts7d[ch] >= plan.max7d[ch]) {
            return ReasonCode.CHANNEL_CAP_7D;
        }
        if (c.contacts30d[ch] >= plan.max30d[ch]) {
            return ReasonCode.CHANNEL_CAP_30D;
        }
        return null;
    }

    private static void dropChannels(FunnelCounts f, int offer, int mask, ReasonCode reason) {
        if (mask == 0) {
            return;
        }
        for (int ch = 0; ch < Channel.count(); ch++) {
            if ((mask & (1 << ch)) != 0) {
                f.channelDropped[offer][ch][reason.ordinal()]++;
            }
        }
    }

    /** First 8 bytes of SHA-256(campaignSalt + ":" + customerKey). Drives the holdout and cap ranking. */
    private long customerHash(String key) {
        digest.reset();
        digest.update(plan.saltPrefix);
        for (int i = 0; i < 32; i++) {
            keyBytes[i] = (byte) key.charAt(i);
        }
        digest.update(keyBytes, 0, 32);
        return Hashing.prefix(digest.digest());
    }
}
