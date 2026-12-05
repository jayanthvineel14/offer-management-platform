package dev.vineel.decisioning.snapshot;

import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.model.Customer;
import dev.vineel.decisioning.model.ProductDictionary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomerParserTest {

    private static final String ROW = "0123456789abcdef0123456789abcdef,42,QC,FR,120,AFFLUENT,CHQ-PLUS|MTG|CC-TRAVEL,"
            + "VERY_GOOD,150K_PLUS,COMPLETE,N,N,N,N,Y,N,Y,Y,2026-03-20,,2026-03-29,,1,0,2,0,3,0,5,0,2026-03-01";

    private ProductDictionary products;
    private CustomerParser parser;
    private Customer c;

    @BeforeEach
    void setUp() {
        products = new ProductDictionary();
        products.maskFor(List.of("MTG", "CC-TRAVEL", "HISA"));
        products.freeze();
        parser = new CustomerParser(products);
        c = new Customer();
    }

    private static String replace(int column, String value) {
        String[] fields = ROW.split(",", -1);
        fields[column] = value;
        return String.join(",", fields);
    }

    private String rejection(String line) {
        return assertThrows(InvalidRowException.class, () -> parser.parse(line, c)).getMessage();
    }

    @Test
    void headerHasThirtyOneColumns() {
        assertEquals(31, SnapshotFormat.COLUMNS.size());
        assertEquals(31, ROW.split(",", -1).length);
    }

    @Test
    void parsesEveryField() throws InvalidRowException {
        parser.parse(ROW, c);
        assertEquals("0123456789abcdef0123456789abcdef", c.key);
        assertEquals(42, c.age);
        assertEquals("QC", c.province);
        assertEquals("FR", c.language);
        assertEquals(120, c.tenureMonths);
        assertEquals("AFFLUENT", c.segment);
        assertEquals(products.maskFor(List.of("MTG", "CC-TRAVEL")), c.holdings, "untracked CHQ-PLUS is ignored");
        assertEquals("VERY_GOOD", c.creditScoreBand);
        assertEquals(3, c.creditScoreRank);
        assertEquals(4, c.incomeRank);
        assertEquals("COMPLETE", c.kycStatus);
        assertFalse(c.deceased || c.bankrupt || c.delinquent || c.doNotContact);
        assertTrue(c.hasConsent(Channel.EMAIL));
        assertFalse(c.hasConsent(Channel.SMS));
        assertTrue(c.hasConsent(Channel.PUSH));
        assertTrue(c.hasConsent(Channel.DIRECT_MAIL));
        assertEquals((int) LocalDate.of(2026, 3, 20).toEpochDay(), c.lastContact[Channel.EMAIL.ordinal()]);
        assertEquals(Customer.NO_DATE, c.lastContact[Channel.SMS.ordinal()]);
        assertEquals(2, c.contacts7d[Channel.PUSH.ordinal()]);
        assertEquals(5, c.contacts30d[Channel.PUSH.ordinal()]);
        assertEquals(8, c.totalContacts30d());
        assertEquals((int) LocalDate.of(2026, 3, 1).toEpochDay(), c.lastOfferDate);
    }

    @Test
    void emptyProductListAndDatesAreAllowed() throws InvalidRowException {
        parser.parse(replace(6, "").replace(",2026-03-01", ","), c);
        assertEquals(0L, c.holdings);
        assertEquals(Customer.NO_DATE, c.lastOfferDate);
    }

    @Test
    void rejectsRowsThatBreakTheFormat() {
        assertEquals("expected 31 columns, found 30", rejection(ROW.substring(0, ROW.lastIndexOf(','))));
        assertEquals("more than 31 columns", rejection(ROW + ",x"));
        assertEquals("customer_key must be 32 hex characters", rejection(replace(0, "abc")));
        assertEquals("customer_key must be lower-case hex", rejection(replace(0, "0123456789ABCDEF0123456789abcdef")));
        assertEquals("invalid age", rejection(replace(1, "4x")));
        assertEquals("age 131 is outside 0..130", rejection(replace(1, "131")));
        assertEquals("invalid province", rejection(replace(2, "XX")));
        assertEquals("invalid segment", rejection(replace(5, "mass")));
        assertEquals("products_held has an empty product code", rejection(replace(6, "MTG||HISA")));
        assertEquals("invalid credit_score_band", rejection(replace(7, "OK")));
        assertEquals("invalid deceased", rejection(replace(12, "yes")));
        assertEquals("invalid last_contact_email", rejection(replace(18, "2026-02-30")));
        assertEquals("invalid last_offer_date", rejection(replace(30, "2026/03/01")));
        assertEquals("contacts_7d_push is larger than contacts_30d_push", rejection(replace(24, "6")));
    }
}
