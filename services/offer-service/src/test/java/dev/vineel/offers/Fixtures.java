package dev.vineel.offers;

import dev.vineel.offers.domain.Audience;
import dev.vineel.offers.domain.EligibilityRule;
import dev.vineel.offers.domain.OfferContent;
import dev.vineel.offers.domain.OfferDraft;
import dev.vineel.offers.domain.RuleType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Sample offers for unit tests. Names and segments are fictional. */
public final class Fixtures {

    public static final LocalDate APRIL_1 = LocalDate.of(2026, 4, 1);
    public static final LocalDate APRIL_30 = LocalDate.of(2026, 4, 30);

    private Fixtures() {
    }

    public static OfferDraft draft() {
        return draft("Spring Cashback", "CC-CASHBACK", "15", APRIL_1, APRIL_30);
    }

    public static OfferDraft draft(String name, String productCode, String discount, LocalDate start, LocalDate end) {
        OfferContent content = new OfferContent(
                name,
                productCode,
                new BigDecimal(discount),
                start,
                end,
                new BigDecimal("250000"),
                List.of(
                        new EligibilityRule(RuleType.MIN_AGE, List.of("18")),
                        new EligibilityRule(RuleType.PROVINCE, List.of("ON", "QC"))));
        return new OfferDraft(content, new Audience("MASS_RETAIL", List.of("EMAIL", "SMS"), 10));
    }

    public static OfferDraft withContent(OfferDraft draft, OfferContent content) {
        return new OfferDraft(content, draft.audience());
    }

    public static OfferDraft withAudience(OfferDraft draft, Audience audience) {
        return new OfferDraft(draft.content(), audience);
    }

    public static OfferDraft withDiscount(OfferDraft draft, String discount) {
        OfferContent c = draft.content();
        return withContent(draft, new OfferContent(c.name(), c.productCode(), new BigDecimal(discount),
                c.startDate(), c.endDate(), c.budgetCap(), c.eligibility()));
    }

    public static OfferDraft withRules(OfferDraft draft, List<EligibilityRule> rules) {
        OfferContent c = draft.content();
        return withContent(draft, new OfferContent(c.name(), c.productCode(), c.discountPercent(),
                c.startDate(), c.endDate(), c.budgetCap(), rules));
    }

    public static OfferDraft withDates(OfferDraft draft, LocalDate start, LocalDate end) {
        OfferContent c = draft.content();
        return withContent(draft, new OfferContent(c.name(), c.productCode(), c.discountPercent(),
                start, end, c.budgetCap(), c.eligibility()));
    }
}
