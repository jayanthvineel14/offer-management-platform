package dev.vineel.decisioning.model;

/**
 * One row of the customer snapshot after parsing, plus any contact history
 * recorded since the snapshot was taken. Instances are mutable and reused by
 * a worker thread from row to row to keep allocation low.
 */
public final class Customer {

    /** Marks a date column that was empty. */
    public static final int NO_DATE = Integer.MIN_VALUE;

    public String key;
    public int age;
    public String province;
    public String language;
    public int tenureMonths;
    public String segment;
    /** Bit set over the run's product dictionary; codes no offer refers to are not tracked. */
    public long holdings;
    public String creditScoreBand;
    public int creditScoreRank;
    public String incomeBand;
    public int incomeRank;
    public String kycStatus;
    public boolean delinquent;
    public boolean bankrupt;
    public boolean deceased;
    public boolean doNotContact;
    /** Bit per {@link Channel}: set when the customer agreed to be contacted on it. */
    public int consentMask;
    /** Per channel, as epoch days, {@link #NO_DATE} when never contacted. */
    public final int[] lastContact = new int[Channel.count()];
    public final int[] contacts7d = new int[Channel.count()];
    public final int[] contacts30d = new int[Channel.count()];
    public int lastOfferDate = NO_DATE;

    public int totalContacts30d() {
        int total = 0;
        for (int n : contacts30d) {
            total += n;
        }
        return total;
    }

    public boolean hasConsent(Channel channel) {
        return (consentMask & channel.bit()) != 0;
    }
}
