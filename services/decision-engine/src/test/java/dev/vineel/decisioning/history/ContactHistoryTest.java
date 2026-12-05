package dev.vineel.decisioning.history;

import dev.vineel.decisioning.TestSupport;
import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.model.Customer;
import dev.vineel.decisioning.model.ProductDictionary;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContactHistoryTest {

    private static final LocalDate AS_OF = LocalDate.of(2026, 3, 20);
    private static final LocalDate SEND = LocalDate.of(2026, 4, 1);

    private static ContactHistory load(ProductDictionary products, String... lines) throws IOException {
        Path dir = TestSupport.tempDir();
        try {
            Path file = dir.resolve("history.csv");
            Files.writeString(file, ContactHistory.HEADER + "\n" + String.join("\n", lines) + "\n");
            return ContactHistory.load(file, AS_OF, SEND, products);
        } finally {
            TestSupport.delete(dir);
        }
    }

    private static int day(String date) {
        return (int) LocalDate.parse(date).toEpochDay();
    }

    @Test
    void sendsAfterTheSnapshotAddToContactCounts() throws IOException {
        String k = TestSupport.key(1);
        ContactHistory history = load(new ProductDictionary(),
                k + ",EMAIL,SENT,2026-03-28,",   // 4 days before send: 7d and 30d
                k + ",EMAIL,SENT,2026-03-22,",   // 10 days before send: 30d only
                k + ",EMAIL,SENT,2026-03-19,",   // before the snapshot date: already counted there
                k + ",SMS,OPENED,2026-03-29,",
                k + ",PUSH,SENT,2026-04-01,");   // on the send date: ignored
        Customer c = TestSupport.customer(k);
        c.contacts7d[Channel.EMAIL.ordinal()] = 1;
        c.contacts30d[Channel.EMAIL.ordinal()] = 2;
        history.applyTo(c);
        assertEquals(2, c.contacts7d[Channel.EMAIL.ordinal()]);
        assertEquals(4, c.contacts30d[Channel.EMAIL.ordinal()]);
        assertEquals(day("2026-03-28"), c.lastContact[Channel.EMAIL.ordinal()]);
        assertEquals(day("2026-03-28"), c.lastOfferDate);
        assertEquals(Customer.NO_DATE, c.lastContact[Channel.PUSH.ordinal()]);
        assertEquals(4, history.events());
        assertEquals(1, history.customers());
    }

    @Test
    void unsubscribeWithdrawsConsentAndApplicationMarksTheProductHeld() throws IOException {
        ProductDictionary products = new ProductDictionary();
        long travel = products.maskFor("CC-TRAVEL");
        products.freeze();
        String k = TestSupport.key(2);
        ContactHistory history = load(products,
                k + ",SMS,UNSUBSCRIBED,2026-03-25,",
                k + ",PUSH,UNSUBSCRIBED,2026-04-01,",
                k + ",,APPLIED,2026-03-26,CC-TRAVEL",
                k + ",,APPLIED,2026-03-26,HISA");
        Customer c = TestSupport.customer(k);
        history.applyTo(c);
        assertFalse(c.hasConsent(Channel.SMS));
        assertFalse(c.hasConsent(Channel.PUSH), "a withdrawal on the send date still applies");
        assertTrue(c.hasConsent(Channel.EMAIL));
        assertEquals(travel, c.holdings, "codes the run does not track are ignored");

        Customer other = TestSupport.customer(TestSupport.key(3));
        history.applyTo(other);
        assertTrue(other.hasConsent(Channel.SMS));
    }

    @Test
    void rejectsMalformedFiles() {
        String k = TestSupport.key(1);
        assertEquals("contact history line 2: unknown event_type BOUNCED",
                assertThrows(IOException.class, () -> load(new ProductDictionary(), k + ",EMAIL,BOUNCED,2026-03-25,"))
                        .getMessage());
        assertEquals("contact history line 2: unknown channel \"FAX\"",
                assertThrows(IOException.class, () -> load(new ProductDictionary(), k + ",FAX,SENT,2026-03-25,"))
                        .getMessage());
        assertTrue(assertThrows(IOException.class, () -> load(new ProductDictionary(), k + ",EMAIL,SENT,25/03/2026,"))
                .getMessage().startsWith("contact history line 2: invalid event_date"));
    }

    @Test
    void emptyHistoryChangesNothing() {
        Customer c = TestSupport.customer(TestSupport.key(1));
        ContactHistory.empty().applyTo(c);
        assertEquals(15, c.consentMask);
    }
}
