package dev.vineel.decisioning;

import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.model.Customer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Shared builders for engine tests. */
public final class TestSupport {

    public static final String SEND_DATE = "2026-04-01";

    private TestSupport() {
    }

    /** A customer who passes every check: adult in Ontario, good credit, consent on all channels, no contact history. */
    public static Customer customer(String key) {
        Customer c = new Customer();
        c.key = key;
        c.age = 35;
        c.province = "ON";
        c.language = "EN";
        c.tenureMonths = 60;
        c.segment = "MASS_RETAIL";
        c.creditScoreBand = "GOOD";
        c.creditScoreRank = 2;
        c.incomeBand = "60K_100K";
        c.incomeRank = 2;
        c.kycStatus = "COMPLETE";
        c.consentMask = (1 << Channel.count()) - 1;
        Arrays.fill(c.lastContact, Customer.NO_DATE);
        c.lastOfferDate = Customer.NO_DATE;
        return c;
    }

    public static String key(int n) {
        return String.format("%032x", n);
    }

    /** Fluent builder for one offer of a test manifest. */
    public static final class Offer {
        String id;
        String product = "CC-TRAVEL";
        List<String> channels = List.of("EMAIL");
        int priority = 50;
        String valueScore = "10";
        long cap = 1_000_000;
        int control;
        int minimumAge = 18;
        boolean ageOfMajority = true;
        String holding = "{}";
        String eligibility;
        String personalization = "[\"language\"]";
        String start = "2026-04-01";
        String end = "2026-04-30";

        public Offer(String id) {
            this.id = id;
        }

        public Offer product(String p) { product = p; return this; }
        public Offer channels(String... c) { channels = List.of(c); return this; }
        public Offer priority(int p) { priority = p; return this; }
        public Offer value(String v) { valueScore = v; return this; }
        public Offer cap(long c) { cap = c; return this; }
        public Offer control(int percent) { control = percent; return this; }
        public Offer minimumAge(int age, boolean majority) { minimumAge = age; ageOfMajority = majority; return this; }
        public Offer holding(String json) { holding = json; return this; }
        public Offer eligibility(String json) { eligibility = json; return this; }
        public Offer personalization(String json) { personalization = json; return this; }
        public Offer window(String s, String e) { start = s; end = e; return this; }

        String json() {
            List<String> quoted = new ArrayList<>();
            channels.forEach(c -> quoted.add("\"" + c + "\""));
            return "{\"offerId\": \"" + id + "\", \"version\": 1, \"contentHash\": \"" + "ab".repeat(32) + "\","
                    + " \"productCode\": \"" + product + "\", \"channels\": " + quoted + ","
                    + " \"priority\": " + priority + ", \"valueScore\": " + valueScore + ", \"audienceCap\": " + cap + ","
                    + " \"controlGroupPercent\": " + control + ", \"minimumAge\": " + minimumAge + ","
                    + " \"ageOfMajority\": " + ageOfMajority + ", \"holding\": " + holding + ","
                    + " \"startDate\": \"" + start + "\", \"endDate\": \"" + end + "\","
                    + " \"personalization\": " + personalization
                    + (eligibility == null ? "" : ", \"eligibility\": " + eligibility) + "}";
        }
    }

    /** Contact policy used by most tests: wide enough that only the test's own data trips it. */
    public static final String POLICY = """
            {"coolOffDays": 14, "globalMax30d": 10, "channels": {
              "EMAIL": {"minDaysBetween": 3, "max7d": 2, "max30d": 4},
              "SMS": {"minDaysBetween": 7, "max7d": 1, "max30d": 2},
              "PUSH": {"minDaysBetween": 2, "max7d": 3, "max30d": 4},
              "DIRECT_MAIL": {"minDaysBetween": 21, "max7d": 1, "max30d": 1}}}""";

    public static String manifest(String salt, int maxOffers, Offer... offers) {
        List<String> items = new ArrayList<>();
        for (Offer o : offers) {
            items.add(o.json());
        }
        return "{\"runId\": \"test-run\", \"campaignSalt\": \"" + salt + "\", \"sendDate\": \"" + SEND_DATE + "\","
                + " \"maxOffersPerCustomer\": " + maxOffers + ", \"contactPolicy\": " + POLICY + ","
                + " \"offers\": [" + String.join(",", items) + "]}";
    }

    public static Path resource(String name) {
        URL url = TestSupport.class.getResource("/" + name);
        if (url == null) {
            throw new IllegalStateException("missing test resource " + name);
        }
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Path tempDir() {
        try {
            return Files.createTempDirectory("decision-engine-test");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static void delete(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Every file in dir, by name, as bytes. */
    public static List<String> fileNames(Path dir) {
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(p -> p.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
