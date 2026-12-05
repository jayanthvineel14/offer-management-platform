package dev.vineel.decisioning.history;

import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.model.Customer;
import dev.vineel.decisioning.model.ProductDictionary;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;

/**
 * Contact history recorded by the platform after the snapshot was taken,
 * exported by offer-service for each run. It is overlaid on the snapshot so a
 * run sees today's consent and contact counts rather than yesterday's:
 *
 * <ul>
 *   <li>{@code SENT} counts as a contact on its channel and as the latest offer;
 *       only sends after the snapshot date add to the 7- and 30-day counts,
 *       because earlier ones are already in the snapshot</li>
 *   <li>{@code UNSUBSCRIBED} withdraws consent on its channel, whatever its date</li>
 *   <li>{@code APPLIED} marks the product as held, so it is not offered again</li>
 *   <li>{@code OPENED} and {@code CLICKED} are kept by offer-service for reporting and ignored here</li>
 * </ul>
 *
 * The overlay is held in memory; its size grows with the customers the
 * platform contacted since the last snapshot, not with the snapshot.
 */
public final class ContactHistory {

    public static final String HEADER = "customer_key,channel,event_type,event_date,product_code";

    private static final ContactHistory EMPTY = new ContactHistory(Map.of(), 0);

    private final Map<String, Entry> entries;
    private final long events;

    private ContactHistory(Map<String, Entry> entries, long events) {
        this.entries = entries;
        this.events = events;
    }

    public static ContactHistory empty() {
        return EMPTY;
    }

    public long events() {
        return events;
    }

    public int customers() {
        return entries.size();
    }

    public static ContactHistory load(Path file, LocalDate snapshotAsOf, LocalDate sendDate,
                                      ProductDictionary products) throws IOException {
        Map<String, Entry> entries = new HashMap<>();
        long events = 0;
        int send = (int) sendDate.toEpochDay();
        int asOf = (int) snapshotAsOf.toEpochDay();
        try (BufferedReader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String header = in.readLine();
            if (!HEADER.equals(header)) {
                throw new IOException("contact history " + file + " must start with the header " + HEADER);
            }
            String line;
            long lineNo = 1;
            while ((line = in.readLine()) != null) {
                lineNo++;
                if (line.isEmpty()) {
                    continue;
                }
                String[] f = line.split(",", -1);
                if (f.length != 5) {
                    throw new IOException("contact history line " + lineNo + ": expected 5 columns");
                }
                int date;
                try {
                    date = (int) LocalDate.parse(f[3]).toEpochDay();
                } catch (DateTimeException e) {
                    throw new IOException("contact history line " + lineNo + ": invalid event_date", e);
                }
                // A withdrawal of consent applies whenever it happened; other events
                // on or after the send date belong to a later run.
                if (date >= send && !f[2].equals("UNSUBSCRIBED")) {
                    continue;
                }
                Entry entry = entries.computeIfAbsent(f[0], k -> new Entry());
                events++;
                switch (f[2]) {
                    case "SENT" -> {
                        int ch = channel(f[1], lineNo);
                        entry.lastContact[ch] = Math.max(entry.lastContact[ch], date);
                        entry.lastOffer = Math.max(entry.lastOffer, date);
                        if (date > asOf) {
                            int age = send - date;
                            if (age <= 7) {
                                entry.extra7d[ch]++;
                            }
                            if (age <= 30) {
                                entry.extra30d[ch]++;
                            }
                        }
                    }
                    case "UNSUBSCRIBED" -> entry.revokedMask |= 1 << channel(f[1], lineNo);
                    case "APPLIED" -> entry.applied |= products.maskOf(f[4], 0, f[4].length());
                    case "OPENED", "CLICKED" -> {
                        // Responses are reported by offer-service; they do not change a decision.
                    }
                    default -> throw new IOException("contact history line " + lineNo + ": unknown event_type " + f[2]);
                }
            }
        }
        return new ContactHistory(entries, events);
    }

    /** Applies the history recorded for this customer, if any. */
    public void applyTo(Customer c) {
        if (entries.isEmpty()) {
            return;
        }
        Entry e = entries.get(c.key);
        if (e == null) {
            return;
        }
        c.consentMask &= ~e.revokedMask;
        c.holdings |= e.applied;
        for (int ch = 0; ch < Channel.count(); ch++) {
            c.contacts7d[ch] += e.extra7d[ch];
            c.contacts30d[ch] += e.extra30d[ch];
            c.lastContact[ch] = Math.max(c.lastContact[ch], e.lastContact[ch]);
        }
        c.lastOfferDate = Math.max(c.lastOfferDate, e.lastOffer);
    }

    private static int channel(String name, long lineNo) throws IOException {
        try {
            return Channel.parse(name).ordinal();
        } catch (IllegalArgumentException e) {
            throw new IOException("contact history line " + lineNo + ": " + e.getMessage(), e);
        }
    }

    private static final class Entry {
        final int[] extra7d = new int[Channel.count()];
        final int[] extra30d = new int[Channel.count()];
        final int[] lastContact = {Customer.NO_DATE, Customer.NO_DATE, Customer.NO_DATE, Customer.NO_DATE};
        int lastOffer = Customer.NO_DATE;
        int revokedMask;
        long applied;
    }
}
