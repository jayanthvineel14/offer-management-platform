package dev.vineel.decisioning.rules;

import dev.vineel.decisioning.model.Vocabulary;

import java.util.List;

/** Snapshot attributes that eligibility rules may refer to, with their value types. */
public enum Attribute {
    AGE("age", Kind.INTEGER, null),
    TENURE_MONTHS("tenureMonths", Kind.INTEGER, null),
    PROVINCE("province", Kind.CATEGORY, Vocabulary.PROVINCES),
    LANGUAGE("language", Kind.CATEGORY, Vocabulary.LANGUAGES),
    SEGMENT("segment", Kind.CATEGORY, null),
    KYC_STATUS("kycStatus", Kind.CATEGORY, Vocabulary.KYC_STATUSES),
    CREDIT_SCORE_BAND("creditScoreBand", Kind.ORDERED, Vocabulary.CREDIT_SCORE_BANDS),
    INCOME_BAND("incomeBand", Kind.ORDERED, Vocabulary.INCOME_BANDS),
    PRODUCTS_HELD("productsHeld", Kind.PRODUCT_SET, null);

    /** How an attribute's values compare. */
    public enum Kind {
        INTEGER, CATEGORY, ORDERED, PRODUCT_SET
    }

    private final String jsonName;
    private final Kind kind;
    /** Allowed values for closed categories and ordered bands; null when open. */
    private final List<String> vocabulary;

    Attribute(String jsonName, Kind kind, List<String> vocabulary) {
        this.jsonName = jsonName;
        this.kind = kind;
        this.vocabulary = vocabulary;
    }

    public String jsonName() {
        return jsonName;
    }

    public Kind kind() {
        return kind;
    }

    public List<String> vocabulary() {
        return vocabulary;
    }

    public static Attribute byJsonName(String name) {
        for (Attribute a : values()) {
            if (a.jsonName.equals(name)) {
                return a;
            }
        }
        return null;
    }
}
