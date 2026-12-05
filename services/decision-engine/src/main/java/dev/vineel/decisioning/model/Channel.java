package dev.vineel.decisioning.model;

/**
 * Contact channels. The ordinal is used as a bit position in channel masks
 * and fixes the order channels are listed in outputs.
 */
public enum Channel {
    EMAIL("email"),
    SMS("sms"),
    PUSH("push"),
    DIRECT_MAIL("mail");

    private static final Channel[] ALL = values();

    private final String columnSuffix;

    Channel(String columnSuffix) {
        this.columnSuffix = columnSuffix;
    }

    /** Suffix of this channel's snapshot columns, for example {@code consent_mail}. */
    public String columnSuffix() {
        return columnSuffix;
    }

    public int bit() {
        return 1 << ordinal();
    }

    public static Channel byOrdinal(int ordinal) {
        return ALL[ordinal];
    }

    public static int count() {
        return ALL.length;
    }

    /** Parses an exact channel name such as {@code DIRECT_MAIL}. */
    public static Channel parse(String name) {
        for (Channel c : ALL) {
            if (c.name().equals(name)) {
                return c;
            }
        }
        throw new IllegalArgumentException("unknown channel \"" + name + "\"");
    }
}
