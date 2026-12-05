package dev.vineel.decisioning.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * Why a customer-offer pair, or one channel of it, was dropped. Every drop is
 * counted under exactly one reason: the first check that failed.
 */
public enum ReasonCode {
    DECEASED(Stage.HARD_EXCLUSION, false),
    DO_NOT_CONTACT(Stage.HARD_EXCLUSION, false),
    BANKRUPTCY(Stage.HARD_EXCLUSION, false),
    DELINQUENT(Stage.HARD_EXCLUSION, false),
    KYC_INCOMPLETE(Stage.HARD_EXCLUSION, false),
    UNDER_MINIMUM_AGE(Stage.HARD_EXCLUSION, false),

    /** No channel of the offer has the customer's consent. */
    NO_CONSENT(Stage.CONSENT, true),

    ALREADY_HOLDS(Stage.PRODUCT_HOLDING, false),
    CONFLICTING_PRODUCT(Stage.PRODUCT_HOLDING, false),
    MISSING_REQUIRED_PRODUCT(Stage.PRODUCT_HOLDING, false),

    INELIGIBLE(Stage.ELIGIBILITY, false),

    COOL_OFF(Stage.CONTACT_POLICY, false),
    GLOBAL_CAP_30D(Stage.CONTACT_POLICY, false),
    CHANNEL_MIN_GAP(Stage.CONTACT_POLICY, true),
    CHANNEL_CAP_7D(Stage.CONTACT_POLICY, true),
    CHANNEL_CAP_30D(Stage.CONTACT_POLICY, true),

    CONTROL_GROUP(Stage.HOLDOUT, false),

    ARBITRATION_LOST(Stage.ARBITRATION, true),

    AUDIENCE_CAP(Stage.AUDIENCE_CAP, true);

    private static final ReasonCode[] ALL = values();

    private final Stage stage;
    private final boolean channelLevel;

    ReasonCode(Stage stage, boolean channelLevel) {
        this.stage = stage;
        this.channelLevel = channelLevel;
    }

    public Stage stage() {
        return stage;
    }

    /** True for reasons that can remove a single channel while the offer survives on others. */
    public boolean channelLevel() {
        return channelLevel;
    }

    public static int count() {
        return ALL.length;
    }

    public static ReasonCode byOrdinal(int ordinal) {
        return ALL[ordinal];
    }

    public static List<ReasonCode> of(Stage stage) {
        List<ReasonCode> out = new ArrayList<>();
        for (ReasonCode r : ALL) {
            if (r.stage == stage) {
                out.add(r);
            }
        }
        return out;
    }
}
