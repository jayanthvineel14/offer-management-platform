package dev.vineel.decisioning.snapshot;

import java.util.List;

/**
 * Column layout of the customer snapshot: an unquoted, comma-separated file
 * with a header row, usually gzip-compressed. No field may contain a comma.
 *
 * <ul>
 *   <li>{@code customer_key}: 32 lower-case hex characters, a keyed hash of the customer id; the snapshot carries no names, emails or phone numbers</li>
 *   <li>flags are {@code Y} or {@code N}; dates are {@code yyyy-mm-dd} or empty</li>
 *   <li>{@code products_held}: product codes separated by {@code |}, possibly empty</li>
 *   <li>{@code contacts_7d_*} and {@code contacts_30d_*}: contacts on the channel in the 7 and 30 days before the snapshot date</li>
 * </ul>
 *
 * A control file next to the snapshot ({@code <snapshot>.control.json}) gives
 * the snapshot date and the row count, so a truncated extract is caught.
 */
public final class SnapshotFormat {

    public static final List<String> COLUMNS = List.of(
            "customer_key", "age", "province", "language", "tenure_months", "segment", "products_held",
            "credit_score_band", "income_band", "kyc_status", "delinquent", "bankrupt", "deceased", "do_not_contact",
            "consent_email", "consent_sms", "consent_push", "consent_mail",
            "last_contact_email", "last_contact_sms", "last_contact_push", "last_contact_mail",
            "contacts_7d_email", "contacts_7d_sms", "contacts_7d_push", "contacts_7d_mail",
            "contacts_30d_email", "contacts_30d_sms", "contacts_30d_push", "contacts_30d_mail",
            "last_offer_date");

    public static final String HEADER = String.join(",", COLUMNS);

    static final int KEY = 0;
    static final int AGE = 1;
    static final int PROVINCE = 2;
    static final int LANGUAGE = 3;
    static final int TENURE = 4;
    static final int SEGMENT = 5;
    static final int PRODUCTS = 6;
    static final int CREDIT = 7;
    static final int INCOME = 8;
    static final int KYC = 9;
    static final int DELINQUENT = 10;
    static final int BANKRUPT = 11;
    static final int DECEASED = 12;
    static final int DO_NOT_CONTACT = 13;
    static final int CONSENT = 14;
    static final int LAST_CONTACT = 18;
    static final int CONTACTS_7D = 22;
    static final int CONTACTS_30D = 26;
    static final int LAST_OFFER = 30;

    private SnapshotFormat() {
    }

    public static String controlFileFor(String snapshotPath) {
        return snapshotPath + ".control.json";
    }
}
