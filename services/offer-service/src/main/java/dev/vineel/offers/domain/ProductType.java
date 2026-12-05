package dev.vineel.offers.domain;

import java.util.List;

/**
 * Product families. Each requires its legal disclaimer to mention certain
 * terms: borrowing products the APR, deposit products CDIC coverage, and
 * creditor insurance that it is optional. The phrases are illustrative
 * compliance rules for this sample, not legal advice.
 */
public enum ProductType {
    CREDIT_CARD("Credit card", List.of("APR")),
    PERSONAL_LENDING("Personal lending", List.of("APR")),
    MORTGAGE("Mortgage", List.of("APR")),
    AUTO_LOAN("Auto loan", List.of("APR")),
    DEPOSIT("Savings and GICs", List.of("CDIC")),
    CHEQUING("Chequing", List.of("CDIC")),
    REGISTERED_INVESTING("Registered investing", List.of()),
    CREDITOR_INSURANCE("Creditor insurance", List.of("optional"));

    private final String label;
    private final List<String> disclaimerPhrases;

    ProductType(String label, List<String> disclaimerPhrases) {
        this.label = label;
        this.disclaimerPhrases = disclaimerPhrases;
    }

    public String label() {
        return label;
    }

    public List<String> disclaimerPhrases() {
        return disclaimerPhrases;
    }
}
