package dev.vineel.offers.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static dev.vineel.offers.domain.TermConstraint.atMost;
import static dev.vineel.offers.domain.TermConstraint.requires;
import static dev.vineel.offers.domain.TermField.bool;
import static dev.vineel.offers.domain.TermField.choice;
import static dev.vineel.offers.domain.TermField.decimal;
import static dev.vineel.offers.domain.TermField.integer;
import static dev.vineel.offers.domain.TermField.integerOptions;

/**
 * Products and their offer-terms schemas. The default catalog is fictional
 * sample data: product names, limits and rate bounds are illustrative.
 */
public final class ProductCatalog {

    private final Map<String, Product> products = new LinkedHashMap<>();

    public ProductCatalog(List<Product> products) {
        for (Product p : products) {
            this.products.put(p.code(), p);
        }
    }

    public static ProductCatalog defaultCatalog() {
        return new ProductCatalog(List.of(
                card("CC-CASHBACK", "Cashback Mastercard", "STANDARD", false, 500, 15_000, 0, List.of()),
                card("CC-LOWRATE", "Low Rate Visa", "STANDARD", true, 500, 20_000, 0, List.of()),
                card("CC-TRAVEL", "Travel Rewards Visa", "PREMIUM", true, 5_000, 50_000, 50_000, List.of("CC-INFINITE")),
                card("CC-INFINITE", "Infinite Privilege Visa", "PRESTIGE", true, 10_000, 100_000, 100_000, List.of()),
                lending("PL-LOAN", "Personal Loan", ProductType.PERSONAL_LENDING, List.of(
                        decimal("rate", "Promotional rate", "%", "6.99", "19.99", 2, true),
                        integerOptions("termMonths", "Term", "months", true, 12, 24, 36, 48, 60),
                        integer("amountMin", "Minimum amount", "$", 1_000, 50_000, true),
                        integer("amountMax", "Maximum amount", "$", 1_000, 50_000, true)),
                        List.of(atMost("amountMin", "amountMax")), List.of()),
                lending("LOC-FLEX", "Flex Line of Credit", ProductType.PERSONAL_LENDING, List.of(
                        decimal("introRate", "Introductory rate", "%", "3.99", "12.99", 2, true),
                        integer("introRateMonths", "Introductory period", "months", 1, 12, true),
                        integer("limitMin", "Minimum limit", "$", 5_000, 100_000, true),
                        integer("limitMax", "Maximum limit", "$", 5_000, 100_000, true)),
                        List.of(atMost("limitMin", "limitMax")), List.of()),
                lending("MTG-RENEWAL", "Mortgage Renewal", ProductType.MORTGAGE, List.of(
                        integer("rateDiscountBps", "Rate discount", "bps", 5, 150, true),
                        integerOptions("termYears", "Term", "years", true, 1, 2, 3, 4, 5, 7, 10),
                        decimal("cashbackPercent", "Cash back", "%", "0", "3", 2, false)),
                        List.of(), List.of("MTG")),
                lending("AUTO-LOAN", "Auto Loan", ProductType.AUTO_LOAN, List.of(
                        decimal("rate", "Promotional rate", "%", "3.99", "12.99", 2, true),
                        integerOptions("termMonths", "Term", "months", true, 36, 48, 60, 72, 84),
                        integer("amountMin", "Minimum amount", "$", 5_000, 75_000, true),
                        integer("amountMax", "Maximum amount", "$", 5_000, 75_000, true)),
                        List.of(atMost("amountMin", "amountMax")), List.of()),
                deposit("GIC-TERM", "Term GIC", ProductType.DEPOSIT, List.of(
                        decimal("bonusRate", "Bonus rate", "%", "0.05", "1.50", 2, true),
                        integerOptions("termMonths", "Term", "months", true, 6, 12, 18, 24, 36, 48, 60),
                        integer("minimumDeposit", "Minimum deposit", "$", 500, 100_000, true)), List.of()),
                deposit("HISA", "High Interest Savings", ProductType.DEPOSIT, List.of(
                        decimal("promoRate", "Promotional rate", "%", "0.50", "6.00", 2, true),
                        integer("promoDays", "Promotional period", "days", 30, 180, true),
                        integer("newMoneyMinimum", "New money minimum", "$", 0, 250_000, false)), List.of()),
                deposit("CHQ-PLUS", "Plus Chequing Package", ProductType.CHEQUING, List.of(
                        integer("feeWaiverMonths", "Monthly fee waived for", "months", 1, 12, true),
                        integer("cashBonus", "Cash bonus", "$", 0, 600, false),
                        bool("directDepositRequired", "Requires a direct deposit", true)), List.of()),
                investing("INV-TFSA", "Tax-Free Savings Account"),
                investing("INV-RRSP", "Registered Retirement Savings Plan"),
                new Product("INS-CREDITOR", "Creditor Insurance", ProductType.CREDITOR_INSURANCE, null, List.of(
                        integer("premiumDiscountPercent", "Premium discount", "%", 0, 25, false),
                        integer("freeMonths", "Free months", "months", 0, 3, true),
                        choice("coverage", "Coverage", true, "LIFE", "LIFE_AND_DISABILITY", "CRITICAL_ILLNESS")),
                        List.of(), 18, true, List.of(), List.of("PL-LOAN", "LOC-FLEX", "MTG", "AUTO-LOAN"))));
    }

    private static Product card(String code, String name, String tier, boolean annualFee, long limitMin, long limitMax,
                                long maxBonusPoints, List<String> excludeIfHolds) {
        List<TermField> terms = new ArrayList<>(List.of(
                decimal("introRate", "Introductory purchase rate", "%", "0", "19.99", 2, false),
                integer("introRateMonths", "Introductory period", "months", 1, 12, false),
                integer("creditLimitMin", "Minimum credit limit", "$", limitMin, limitMax, true),
                integer("creditLimitMax", "Maximum credit limit", "$", limitMin, limitMax, true)));
        if (annualFee) {
            terms.add(integer("annualFeeWaiverMonths", "Annual fee waived for", "months", 0, 12, false));
        }
        if (maxBonusPoints > 0) {
            terms.add(integer("welcomeBonusPoints", "Welcome bonus", "points", 0, maxBonusPoints, false));
        }
        return new Product(code, name, ProductType.CREDIT_CARD, tier, terms,
                List.of(atMost("creditLimitMin", "creditLimitMax"), requires("introRate", "introRateMonths"),
                        requires("introRateMonths", "introRate")),
                18, true, excludeIfHolds, List.of());
    }

    private static Product lending(String code, String name, ProductType type, List<TermField> terms,
                                   List<TermConstraint> constraints, List<String> requiresAnyOf) {
        return new Product(code, name, type, null, terms, constraints, 18, true, List.of(), requiresAnyOf);
    }

    private static Product deposit(String code, String name, ProductType type, List<TermField> terms,
                                   List<TermConstraint> constraints) {
        return new Product(code, name, type, null, terms, constraints, 18, false, List.of(), List.of());
    }

    private static Product investing(String code, String name) {
        return new Product(code, name, ProductType.REGISTERED_INVESTING, null, List.of(
                decimal("cashBonusPercent", "Cash bonus", "%", "0.10", "2.00", 2, true),
                integer("minimumContribution", "Minimum contribution", "$", 500, 50_000, true),
                integer("bonusCap", "Bonus cap", "$", 50, 1_500, true)),
                List.of(), 18, true, List.of(), List.of());
    }

    public Optional<Product> find(String code) {
        return code == null ? Optional.empty() : Optional.ofNullable(products.get(code));
    }

    public List<Product> all() {
        return List.copyOf(products.values());
    }
}
