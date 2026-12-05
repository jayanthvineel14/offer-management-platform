package dev.vineel.decisioning.model;

import java.util.List;
import java.util.Set;

/**
 * Closed value sets of the customer snapshot. Bands are listed from lowest to
 * highest so rules can compare them ("credit score band at least GOOD").
 */
public final class Vocabulary {

    public static final List<String> PROVINCES = List.of(
            "AB", "BC", "MB", "NB", "NL", "NS", "NT", "NU", "ON", "PE", "QC", "SK", "YT");
    public static final List<String> LANGUAGES = List.of("EN", "FR");
    public static final List<String> CREDIT_SCORE_BANDS = List.of("POOR", "FAIR", "GOOD", "VERY_GOOD", "EXCELLENT");
    public static final List<String> INCOME_BANDS = List.of("UNDER_30K", "30K_60K", "60K_100K", "100K_150K", "150K_PLUS");
    public static final List<String> KYC_STATUSES = List.of("COMPLETE", "PENDING", "EXPIRED");

    /** Provinces and territories where the age of majority is 19 rather than 18. */
    private static final Set<String> MAJORITY_AT_19 = Set.of("BC", "NB", "NL", "NS", "NT", "NU", "YT");

    private Vocabulary() {
    }

    public static int ageOfMajority(String province) {
        return MAJORITY_AT_19.contains(province) ? 19 : 18;
    }

    /** Codes such as segments and product codes: upper-case letters, digits, '_' and '-'. */
    public static boolean isCode(CharSequence s, int start, int end) {
        int length = end - start;
        if (length < 2 || length > 40) {
            return false;
        }
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    public static boolean isCode(String s) {
        return s != null && isCode(s, 0, s.length());
    }
}
