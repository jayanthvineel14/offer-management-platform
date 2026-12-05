package dev.vineel.offers;

import dev.vineel.offers.domain.Audience;
import dev.vineel.offers.domain.EligibilityRule;
import dev.vineel.offers.domain.Message;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferDraft;
import dev.vineel.offers.domain.RuleType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Sample offers for unit tests. Names, products and segments are fictional. */
public final class Fixtures {

    public static final LocalDate APRIL_1 = LocalDate.of(2026, 4, 1);
    public static final LocalDate APRIL_30 = LocalDate.of(2026, 4, 30);

    public static final String CARD_DISCLAIMER =
            "The introductory rate applies to purchases for 6 months, then the standard purchase APR applies.";

    private Fixtures() {
    }

    public static OfferDraft draft() {
        return draft("Spring Cashback", "CC-CASHBACK", "1.99", APRIL_1, APRIL_30);
    }

    /** A credit card offer whose terms are valid for every card in the default catalog. */
    public static OfferDraft draft(String name, String productCode, String introRate, LocalDate start, LocalDate end) {
        OfferContent content = new OfferContent(
                name,
                productCode,
                start,
                end,
                new BigDecimal("250000"),
                cardTerms(introRate),
                CARD_DISCLAIMER,
                messages(),
                List.of(
                        new EligibilityRule(RuleType.MIN_AGE, List.of("18")),
                        new EligibilityRule(RuleType.PROVINCE, List.of("ON", "QC"))));
        return new OfferDraft(content, audience(List.of("EMAIL", "SMS"), 10));
    }

    public static Map<String, Object> cardTerms(String introRate) {
        Map<String, Object> terms = new LinkedHashMap<>();
        terms.put("introRate", new BigDecimal(introRate));
        terms.put("introRateMonths", new BigDecimal("6"));
        terms.put("creditLimitMin", new BigDecimal("5000"));
        terms.put("creditLimitMax", new BigDecimal("15000"));
        return terms;
    }

    public static Map<String, Message> messages() {
        Map<String, Message> messages = new LinkedHashMap<>();
        messages.put("EMAIL", new Message("1.99% on purchases for six months",
                "Your new card is one tap away. Unsubscribe: %%unsub_center_url%%"));
        messages.put("SMS", new Message(null, "1.99% on card purchases for 6 months. Reply STOP to opt out."));
        return messages;
    }

    public static Audience audience(List<String> channels, int controlGroupPercent) {
        return new Audience("MASS_RETAIL", channels, controlGroupPercent, 50, new BigDecimal("120"), 250_000);
    }

    public static OfferDraft withContent(OfferDraft draft, OfferContent content) {
        return new OfferDraft(content, draft.audience());
    }

    public static OfferDraft withAudience(OfferDraft draft, Audience audience) {
        return new OfferDraft(draft.content(), audience);
    }

    public static OfferDraft withTerms(OfferDraft draft, Map<String, Object> terms) {
        OfferContent c = draft.content();
        return withContent(draft, new OfferContent(c.name(), c.productCode(), c.startDate(), c.endDate(), c.budgetCap(),
                terms, c.disclaimer(), c.messages(), c.eligibility()));
    }

    public static OfferDraft withIntroRate(OfferDraft draft, String introRate) {
        Map<String, Object> terms = new LinkedHashMap<>(draft.content().terms());
        terms.put("introRate", new BigDecimal(introRate));
        return withTerms(draft, terms);
    }

    public static OfferDraft withProduct(OfferDraft draft, String productCode, Map<String, Object> terms,
                                         String disclaimer) {
        OfferContent c = draft.content();
        return withContent(draft, new OfferContent(c.name(), productCode, c.startDate(), c.endDate(), c.budgetCap(),
                terms, disclaimer, c.messages(), c.eligibility()));
    }

    public static OfferDraft withMessages(OfferDraft draft, Map<String, Message> messages) {
        OfferContent c = draft.content();
        return withContent(draft, new OfferContent(c.name(), c.productCode(), c.startDate(), c.endDate(), c.budgetCap(),
                c.terms(), c.disclaimer(), messages, c.eligibility()));
    }

    public static OfferDraft withRules(OfferDraft draft, List<EligibilityRule> rules) {
        OfferContent c = draft.content();
        return withContent(draft, new OfferContent(c.name(), c.productCode(), c.startDate(), c.endDate(), c.budgetCap(),
                c.terms(), c.disclaimer(), c.messages(), rules));
    }

    public static OfferDraft withDates(OfferDraft draft, LocalDate start, LocalDate end) {
        OfferContent c = draft.content();
        return withContent(draft, new OfferContent(c.name(), c.productCode(), start, end, c.budgetCap(),
                c.terms(), c.disclaimer(), c.messages(), c.eligibility()));
    }
}
