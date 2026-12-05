package dev.vineel.decisioning.engine;

import dev.vineel.decisioning.TestSupport;
import dev.vineel.decisioning.TestSupport.Offer;
import dev.vineel.decisioning.history.ContactHistory;
import dev.vineel.decisioning.manifest.RunManifest;
import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.model.Customer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One check at a time: each test builds a customer who trips exactly the guardrail under test. */
class DecisionerTest {

    private static final int SEND_DAY = (int) java.time.LocalDate.parse(TestSupport.SEND_DATE).toEpochDay();

    private RunPlan plan;
    private ChunkResult result;

    private void plan(int maxOffers, Offer... offers) {
        plan = RunPlan.compile(RunManifest.parse(TestSupport.manifest("unit", maxOffers, offers)));
        int[] clauses = new int[plan.offers.length];
        for (int i = 0; i < clauses.length; i++) {
            clauses[i] = plan.offers[i].eligibility.clauseCount();
        }
        result = new ChunkResult(new FunnelCounts(plan.offers.length, clauses), plan.offers.length);
    }

    private void decide(Customer c) {
        new Decisioner(plan, ContactHistory.empty()).decide(c, result);
    }

    private long dropped(int offer, ReasonCode reason) {
        return result.funnel.dropped[offer][reason.ordinal()];
    }

    private long channelDropped(int offer, Channel channel, ReasonCode reason) {
        return result.funnel.channelDropped[offer][channel.ordinal()][reason.ordinal()];
    }

    private long assigned(int offer, Channel channel) {
        return result.funnel.assigned[offer][channel.ordinal()];
    }

    private static Customer customer() {
        return TestSupport.customer(TestSupport.key(7));
    }

    @Test
    void hardExclusionsApplyInSeverityOrder() {
        plan(2, new Offer("a"));
        Customer deceased = customer();
        deceased.deceased = true;
        deceased.doNotContact = true;
        decide(deceased);
        Customer dnc = customer();
        dnc.doNotContact = true;
        dnc.bankrupt = true;
        decide(dnc);
        Customer bankrupt = customer();
        bankrupt.bankrupt = true;
        bankrupt.delinquent = true;
        decide(bankrupt);
        Customer delinquent = customer();
        delinquent.delinquent = true;
        delinquent.kycStatus = "EXPIRED";
        decide(delinquent);
        Customer kyc = customer();
        kyc.kycStatus = "PENDING";
        decide(kyc);
        for (ReasonCode r : List.of(ReasonCode.DECEASED, ReasonCode.DO_NOT_CONTACT, ReasonCode.BANKRUPTCY,
                ReasonCode.DELINQUENT, ReasonCode.KYC_INCOMPLETE)) {
            assertEquals(1, dropped(0, r), r.name());
        }
        assertEquals(5, result.funnel.evaluated[0]);
        assertEquals(0, result.funnel.won[0]);
    }

    @Test
    void minimumAgeFollowsTheProvincialAgeOfMajority() {
        plan(2, new Offer("card").minimumAge(18, true), new Offer("gic").product("GIC-TERM").minimumAge(18, false),
                new Offer("loan").product("PL-LOAN").minimumAge(25, false));
        Customer bc18 = customer();
        bc18.age = 18;
        bc18.province = "BC";
        decide(bc18);
        assertEquals(1, dropped(0, ReasonCode.UNDER_MINIMUM_AGE), "BC's age of majority is 19");
        assertEquals(0, dropped(1, ReasonCode.UNDER_MINIMUM_AGE), "no age-of-majority rule on this offer");
        assertEquals(1, dropped(2, ReasonCode.UNDER_MINIMUM_AGE));

        Customer on18 = customer();
        on18.age = 18;
        decide(on18);
        assertEquals(1, dropped(0, ReasonCode.UNDER_MINIMUM_AGE), "Ontario's age of majority is 18");
    }

    @Test
    void consentIsCheckedPerChannel() {
        plan(2, new Offer("a").channels("EMAIL", "SMS"));
        Customer smsOnly = customer();
        smsOnly.consentMask = Channel.SMS.bit();
        decide(smsOnly);
        assertEquals(1, assigned(0, Channel.SMS));
        assertEquals(0, assigned(0, Channel.EMAIL));
        assertEquals(1, channelDropped(0, Channel.EMAIL, ReasonCode.NO_CONSENT));

        Customer none = customer();
        none.consentMask = Channel.PUSH.bit();
        decide(none);
        assertEquals(1, dropped(0, ReasonCode.NO_CONSENT));
        assertEquals(2, channelDropped(0, Channel.EMAIL, ReasonCode.NO_CONSENT));
        assertEquals(1, channelDropped(0, Channel.SMS, ReasonCode.NO_CONSENT));
    }

    @Test
    void productHoldingsExcludeHeldConflictingAndMissingProducts() {
        plan(4, new Offer("card").holding("{\"excludeIfHolds\": [\"CC-INFINITE\"]}"),
                new Offer("renewal").product("MTG-RENEWAL").channels("DIRECT_MAIL")
                        .holding("{\"requiresAnyOf\": [\"MTG\"]}"));
        Customer holder = customer();
        holder.holdings = plan.products.maskFor("CC-TRAVEL");
        decide(holder);
        Customer conflicting = customer();
        conflicting.holdings = plan.products.maskFor("CC-INFINITE");
        decide(conflicting);
        Customer mortgage = customer();
        mortgage.holdings = plan.products.maskFor("MTG");
        decide(mortgage);
        assertEquals(1, dropped(0, ReasonCode.ALREADY_HOLDS));
        assertEquals(1, dropped(0, ReasonCode.CONFLICTING_PRODUCT));
        assertEquals(2, dropped(1, ReasonCode.MISSING_REQUIRED_PRODUCT));
        assertEquals(1, assigned(1, Channel.DIRECT_MAIL));
    }

    @Test
    void eligibilityRecordsTheFirstFailingClause() {
        plan(2, new Offer("a").eligibility("""
                {"all": [{"attribute": "age", "op": "gte", "value": 21},
                         {"attribute": "incomeBand", "op": "atLeast", "value": "100K_150K"}]}"""));
        Customer young = customer();
        young.age = 20;
        decide(young);
        decide(customer());
        assertEquals(2, dropped(0, ReasonCode.INELIGIBLE));
        assertEquals(1, result.funnel.clauseFailures[0][0]);
        assertEquals(1, result.funnel.clauseFailures[0][1]);
    }

    @Test
    void coolOffAndGlobalCapApplyToTheWholeOffer() {
        plan(2, new Offer("a").channels("EMAIL", "PUSH"));
        Customer recent = customer();
        recent.lastOfferDate = SEND_DAY - 13;
        decide(recent);
        Customer settled = customer();
        settled.lastOfferDate = SEND_DAY - 14;
        decide(settled);
        Customer busy = customer();
        busy.contacts30d[Channel.SMS.ordinal()] = 10;
        decide(busy);
        assertEquals(1, dropped(0, ReasonCode.COOL_OFF));
        assertEquals(1, dropped(0, ReasonCode.GLOBAL_CAP_30D));
        assertEquals(1, result.funnel.won[0]);
    }

    @Test
    void channelLimitsRemoveSingleChannels() {
        plan(2, new Offer("a").channels("EMAIL", "SMS", "PUSH"));
        Customer c = customer();
        c.lastContact[Channel.EMAIL.ordinal()] = SEND_DAY - 2;
        c.contacts7d[Channel.SMS.ordinal()] = 1;
        c.contacts30d[Channel.SMS.ordinal()] = 1;
        c.contacts30d[Channel.PUSH.ordinal()] = 4;
        decide(c);
        assertEquals(1, channelDropped(0, Channel.EMAIL, ReasonCode.CHANNEL_MIN_GAP));
        assertEquals(1, channelDropped(0, Channel.SMS, ReasonCode.CHANNEL_CAP_7D));
        assertEquals(1, channelDropped(0, Channel.PUSH, ReasonCode.CHANNEL_CAP_30D));
        assertEquals(1, dropped(0, ReasonCode.CHANNEL_MIN_GAP), "the pair takes the reason of its first channel");

        Customer partly = customer();
        partly.lastContact[Channel.EMAIL.ordinal()] = SEND_DAY - 3;
        partly.contacts30d[Channel.SMS.ordinal()] = 2;
        decide(partly);
        assertEquals(1, assigned(0, Channel.EMAIL), "three days since the last email is enough");
        assertEquals(1, channelDropped(0, Channel.SMS, ReasonCode.CHANNEL_CAP_30D));
        assertEquals(1, assigned(0, Channel.PUSH));
    }

    @Test
    void arbitrationGivesEachChannelToTheBestOffer() {
        plan(2,
                new Offer("low").priority(10).channels("EMAIL"),
                new Offer("high").priority(90).channels("EMAIL", "SMS"),
                new Offer("sms").priority(50).channels("SMS"));
        decide(customer());
        assertEquals(1, assigned(1, Channel.EMAIL));
        assertEquals(1, assigned(1, Channel.SMS));
        assertEquals(1, dropped(0, ReasonCode.ARBITRATION_LOST));
        assertEquals(1, dropped(2, ReasonCode.ARBITRATION_LOST));
        assertEquals(1, channelDropped(2, Channel.SMS, ReasonCode.ARBITRATION_LOST));
    }

    @Test
    void arbitrationBreaksTiesByValueScoreThenOfferId() {
        plan(1,
                new Offer("b-offer").priority(50).value("20.5"),
                new Offer("a-offer").priority(50).value("20.50"),
                new Offer("c-offer").priority(50).value("20.49"));
        decide(customer());
        assertEquals(1, result.funnel.won[1], "equal score, lower offer id wins");
        assertEquals(1, dropped(0, ReasonCode.ARBITRATION_LOST));
        assertEquals(1, dropped(2, ReasonCode.ARBITRATION_LOST));
    }

    @Test
    void customersGetAtMostTheConfiguredNumberOfOffers() {
        plan(2,
                new Offer("one").priority(90).channels("EMAIL"),
                new Offer("two").priority(80).channels("SMS"),
                new Offer("three").priority(70).channels("PUSH"));
        decide(customer());
        assertEquals(1, result.funnel.won[0]);
        assertEquals(1, result.funnel.won[1]);
        assertEquals(1, dropped(2, ReasonCode.ARBITRATION_LOST));
    }

    @Test
    void theGlobalCapLimitsHowManyChannelsAreAssigned() {
        plan(2, new Offer("a").channels("SMS", "EMAIL"));
        Customer c = customer();
        c.contacts30d[Channel.PUSH.ordinal()] = 9;
        decide(c);
        assertEquals(1, assigned(0, Channel.SMS), "the offer's preferred channel comes first");
        assertEquals(0, assigned(0, Channel.EMAIL));
        assertEquals(1, channelDropped(0, Channel.EMAIL, ReasonCode.ARBITRATION_LOST));
    }

    @Test
    void controlGroupMembersAreRecordedAndNotContacted() {
        plan(2, new Offer("held").control(50));
        int held = 0;
        for (int n = 0; n < 200; n++) {
            String key = TestSupport.key(n);
            decide(TestSupport.customer(key));
            boolean expected = Long.remainderUnsigned(Hashing.sha256Prefix("unit:" + key), 10_000) < 5_000;
            if (expected) {
                held++;
                assertTrue(result.control.toString().contains(key + ",held\n"), key);
            }
        }
        assertEquals(held, dropped(0, ReasonCode.CONTROL_GROUP));
        assertEquals(held, result.controlRows);
        assertEquals(200 - held, result.funnel.won[0]);
        assertTrue(held > 70 && held < 130, "about half of 200: " + held);
    }

    @Test
    void audienceRowsCarryOnlyTheKeyAndPersonalizationFields() {
        plan(2, new Offer("a").personalization("[\"province\", \"tenureMonths\"]"));
        Customer c = customer();
        c.province = "QC";
        c.tenureMonths = 14;
        decide(c);
        assertEquals(c.key + ",QC,14\n", result.assignments[0].rows.toString());
    }
}
