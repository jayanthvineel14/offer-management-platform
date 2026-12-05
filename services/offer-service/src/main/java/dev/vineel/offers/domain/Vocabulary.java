package dev.vineel.offers.domain;

import java.util.List;
import java.util.Set;

/**
 * Values of the customer snapshot that eligibility rules may refer to. The
 * decision engine checks rules against the same lists when it compiles them.
 */
public final class Vocabulary {

    public static final Set<String> PROVINCES = Set.of(
            "AB", "BC", "MB", "NB", "NL", "NS", "NT", "NU", "ON", "PE", "QC", "SK", "YT");
    public static final Set<String> LANGUAGES = Set.of("EN", "FR");
    public static final List<String> CREDIT_SCORE_BANDS = List.of("POOR", "FAIR", "GOOD", "VERY_GOOD", "EXCELLENT");
    public static final List<String> INCOME_BANDS = List.of("UNDER_30K", "30K_60K", "60K_100K", "100K_150K", "150K_PLUS");
    /** Holdings that appear in the snapshot but are not offered: an existing mortgage and basic chequing. */
    public static final Set<String> HOLDING_ONLY_CODES = Set.of("MTG", "CHQ-BASIC");

    private Vocabulary() {
    }
}
