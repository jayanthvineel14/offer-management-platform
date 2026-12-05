package dev.vineel.decisioning.snapshot;

import dev.vineel.decisioning.model.Vocabulary;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.SplittableRandom;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/**
 * Writes a synthetic customer snapshot for tests, demos and benchmarks. The
 * same seed always gives the same file.
 *
 * <p>All data is invented. Province weights roughly follow population shares;
 * every other rate (product ownership, consent, credit bands, delinquency) is
 * an illustrative assumption chosen so that each decision stage removes a
 * visible share of customers. None of it describes a real customer base.
 */
public final class SnapshotGenerator {

    private static final String[] PROVINCES = {"ON", "QC", "BC", "AB", "MB", "SK", "NS", "NB", "NL", "PE", "NT", "YT", "NU"};
    private static final double[] PROVINCE_WEIGHTS = {38.5, 22.0, 13.6, 11.8, 3.6, 3.0, 2.6, 2.1, 1.3, 0.4, 0.11, 0.11, 0.10};

    private final SplittableRandom random;
    private final MessageDigest sha256;
    private final long seed;
    private final int asOf;
    private final double[] provinceCdf = cdf(PROVINCE_WEIGHTS);

    public SnapshotGenerator(long seed, LocalDate asOf) {
        this.seed = seed;
        this.random = new SplittableRandom(seed);
        this.asOf = (int) asOf.toEpochDay();
        try {
            this.sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Writes {@code customers} rows plus the control file. A path ending in .gz
     * is compressed. Rows go to a {@code .part} file that is renamed only once
     * complete, so an interrupted run never leaves a snapshot that looks usable.
     */
    public static void generate(Path out, long customers, long seed, LocalDate asOf) throws IOException {
        SnapshotGenerator generator = new SnapshotGenerator(seed, asOf);
        Path parent = out.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path partial = out.resolveSibling(out.getFileName() + ".part");
        try (OutputStream file = Files.newOutputStream(partial);
             OutputStream data = out.toString().endsWith(".gz") ? new FastGzip(file) : file;
             BufferedWriter w = new BufferedWriter(new OutputStreamWriter(data, StandardCharsets.UTF_8), 1 << 20)) {
            w.write(SnapshotFormat.HEADER);
            w.write('\n');
            StringBuilder row = new StringBuilder(256);
            for (long i = 0; i < customers; i++) {
                row.setLength(0);
                generator.row(i, row);
                w.append(row);
            }
        }
        new SnapshotControl(asOf, customers).write(out);
        Files.move(partial, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** Appends one CSV row, newline included, for customer number {@code index}. */
    public void row(long index, StringBuilder out) {
        int age = random.nextDouble() < 0.015 ? 16 + random.nextInt(2) : 18 + (int) (77 * skewedUnit());
        String province = PROVINCES[pick(provinceCdf)];
        String language = random.nextDouble() < frenchShare(province) ? "FR" : "EN";
        int maxTenure = Math.max(0, (age - 16) * 12);
        int tenure = Math.min(maxTenure, (int) (-Math.log(1 - random.nextDouble()) * 108));
        String income = incomeBand(age);
        String credit = creditBand(age, income);
        String segment = segment(age, tenure, income);
        boolean minor = age < 18;

        boolean delinquent = random.nextDouble() < switch (credit) {
            case "POOR" -> 0.22;
            case "FAIR" -> 0.05;
            default -> 0.006;
        };
        boolean bankrupt = random.nextDouble() < (credit.equals("POOR") ? 0.05 : 0.002);
        boolean deceased = random.nextDouble() < (age > 85 ? 0.02 : 0.0015);
        boolean doNotContact = random.nextDouble() < 0.035;
        double kyc = random.nextDouble();
        String kycStatus = kyc < 0.962 ? "COMPLETE" : kyc < 0.986 ? "PENDING" : "EXPIRED";

        out.append(customerKey(index)).append(',')
                .append(age).append(',')
                .append(province).append(',')
                .append(language).append(',')
                .append(tenure).append(',')
                .append(segment).append(',');
        appendProducts(out, age, income, minor);
        out.append(',').append(credit)
                .append(',').append(income)
                .append(',').append(kycStatus)
                .append(',').append(flag(delinquent))
                .append(',').append(flag(bankrupt))
                .append(',').append(flag(deceased))
                .append(',').append(flag(doNotContact));

        double[] consentRates = {0.64, 0.38, 0.42, 0.82};
        for (double rate : consentRates) {
            out.append(',').append(flag(random.nextDouble() < rate));
        }
        double[] contactRates = {0.55, 0.18, 0.35, 0.20};
        int[] last = new int[4];
        int[] n7 = new int[4];
        int[] n30 = new int[4];
        for (int ch = 0; ch < 4; ch++) {
            if (random.nextDouble() < contactRates[ch]) {
                int daysAgo = random.nextInt(45);
                last[ch] = asOf - daysAgo;
                if (daysAgo < 30) {
                    n30[ch] = 1 + (random.nextDouble() < 0.45 ? 1 + random.nextInt(3) : 0);
                    n7[ch] = daysAgo < 7 ? Math.min(n30[ch], 1 + (random.nextDouble() < 0.25 ? 1 : 0)) : 0;
                }
            } else {
                last[ch] = Integer.MIN_VALUE;
            }
        }
        for (int ch = 0; ch < 4; ch++) {
            out.append(',');
            appendDate(out, last[ch]);
        }
        for (int ch = 0; ch < 4; ch++) {
            out.append(',').append(n7[ch]);
        }
        for (int ch = 0; ch < 4; ch++) {
            out.append(',').append(n30[ch]);
        }
        out.append(',');
        appendDate(out, random.nextDouble() < 0.35 ? asOf - random.nextInt(60) : Integer.MIN_VALUE);
        out.append('\n');
    }

    private void appendProducts(StringBuilder out, int age, String income, boolean minor) {
        int start = out.length();
        boolean premiumChequing = !minor && random.nextDouble() < 0.18;
        add(out, start, premiumChequing ? "CHQ-PLUS" : random.nextDouble() < 0.85 ? "CHQ-BASIC" : null);
        add(out, start, random.nextDouble() < 0.22 ? "HISA" : null);
        if (minor) {
            return;
        }
        int incomeRank = Vocabulary.INCOME_BANDS.indexOf(income);
        add(out, start, random.nextDouble() < (age >= 50 ? 0.24 : 0.09) ? "GIC-TERM" : null);
        add(out, start, random.nextDouble() < 0.36 ? "INV-TFSA" : null);
        add(out, start, age < 71 && random.nextDouble() < 0.30 + 0.05 * incomeRank ? "INV-RRSP" : null);
        add(out, start, random.nextDouble() < 0.22 ? "CC-CASHBACK" : null);
        add(out, start, random.nextDouble() < 0.07 ? "CC-LOWRATE" : null);
        add(out, start, random.nextDouble() < 0.05 + 0.04 * incomeRank ? "CC-TRAVEL" : null);
        add(out, start, incomeRank >= 3 && random.nextDouble() < 0.10 ? "CC-INFINITE" : null);
        boolean loc = random.nextDouble() < 0.12;
        boolean loan = random.nextDouble() < 0.06;
        boolean mortgage = random.nextDouble() < (age >= 28 && age <= 70 ? 0.33 : 0.05);
        boolean auto = random.nextDouble() < 0.09;
        add(out, start, loc ? "LOC-FLEX" : null);
        add(out, start, loan ? "PL-LOAN" : null);
        add(out, start, mortgage ? "MTG" : null);
        add(out, start, auto ? "AUTO-LOAN" : null);
        add(out, start, (loc || loan || mortgage || auto) && random.nextDouble() < 0.15 ? "INS-CREDITOR" : null);
    }

    private static void add(StringBuilder out, int start, String code) {
        if (code == null) {
            return;
        }
        if (out.length() > start) {
            out.append('|');
        }
        out.append(code);
    }

    private String incomeBand(int age) {
        double[] weights = age < 25 ? new double[] {55, 30, 12, 2, 1}
                : age < 65 ? new double[] {14, 28, 32, 16, 10}
                : new double[] {26, 36, 24, 9, 5};
        return Vocabulary.INCOME_BANDS.get(pick(cdf(weights)));
    }

    private String creditBand(int age, String income) {
        double[] weights = age < 25 ? new double[] {9, 24, 40, 20, 7} : new double[] {6, 14, 30, 29, 21};
        if (Vocabulary.INCOME_BANDS.indexOf(income) >= 3) {
            weights[3] += 8;
            weights[4] += 10;
        }
        return Vocabulary.CREDIT_SCORE_BANDS.get(pick(cdf(weights)));
    }

    private String segment(int age, int tenure, String income) {
        int incomeRank = Vocabulary.INCOME_BANDS.indexOf(income);
        if (age < 25 && random.nextDouble() < 0.55) {
            return "STUDENT";
        }
        if (tenure < 24 && random.nextDouble() < 0.25) {
            return "NEWCOMER";
        }
        if (incomeRank == 4 && random.nextDouble() < 0.8) {
            return "AFFLUENT";
        }
        if (incomeRank == 3 || (incomeRank == 2 && age < 40 && random.nextDouble() < 0.3)) {
            return "EMERGING_AFFLUENT";
        }
        if (age >= 65 && random.nextDouble() < 0.6) {
            return "SENIOR";
        }
        return "MASS_RETAIL";
    }

    private static double frenchShare(String province) {
        return switch (province) {
            case "QC" -> 0.78;
            case "NB" -> 0.32;
            case "ON" -> 0.04;
            case "MB" -> 0.03;
            default -> 0.01;
        };
    }

    /** Mixture of a triangular and a uniform distribution on [0, 1): most customers are middle-aged. */
    private double skewedUnit() {
        double triangular = (random.nextDouble() + random.nextDouble()) / 2;
        return random.nextDouble() < 0.6 ? triangular * 0.9 : random.nextDouble() * 0.999;
    }

    private int pick(double[] cdf) {
        double u = random.nextDouble();
        for (int i = 0; i < cdf.length - 1; i++) {
            if (u < cdf[i]) {
                return i;
            }
        }
        return cdf.length - 1;
    }

    private static double[] cdf(double[] weights) {
        double total = 0;
        for (double w : weights) {
            total += w;
        }
        double[] cdf = new double[weights.length];
        double running = 0;
        for (int i = 0; i < weights.length; i++) {
            running += weights[i];
            cdf[i] = running / total;
        }
        return cdf;
    }

    /** First 16 bytes of SHA-256("customer:" + seed + ":" + index), as 32 hex characters. */
    private String customerKey(long index) {
        byte[] digest = sha256.digest(("customer:" + seed + ":" + index).getBytes(StandardCharsets.US_ASCII));
        char[] hex = new char[32];
        for (int i = 0; i < 16; i++) {
            hex[2 * i] = Character.forDigit((digest[i] >> 4) & 0xf, 16);
            hex[2 * i + 1] = Character.forDigit(digest[i] & 0xf, 16);
        }
        return new String(hex);
    }

    private static char flag(boolean b) {
        return b ? 'Y' : 'N';
    }

    private static void appendDate(StringBuilder out, int epochDay) {
        if (epochDay != Integer.MIN_VALUE) {
            out.append(LocalDate.ofEpochDay(epochDay));
        }
    }

    /** gzip at the fastest level: the benchmark measures deciding, not compressing test data. */
    private static final class FastGzip extends GZIPOutputStream {
        FastGzip(OutputStream out) throws IOException {
            super(out, 1 << 16);
            def.setLevel(Deflater.BEST_SPEED);
        }
    }
}
