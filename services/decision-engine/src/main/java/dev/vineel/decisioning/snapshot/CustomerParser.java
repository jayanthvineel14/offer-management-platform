package dev.vineel.decisioning.snapshot;

import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.model.Customer;
import dev.vineel.decisioning.model.ProductDictionary;
import dev.vineel.decisioning.model.Vocabulary;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.List;

/**
 * Parses snapshot rows into a reused {@link Customer}. Values from closed
 * vocabularies are mapped onto shared constants without creating substrings,
 * which matters at millions of rows. One instance per thread.
 */
public final class CustomerParser {

    private static final int COLUMNS = SnapshotFormat.COLUMNS.size();

    private final ProductDictionary products;
    private final int[] starts = new int[COLUMNS];
    private final int[] ends = new int[COLUMNS];

    public CustomerParser(ProductDictionary products) {
        this.products = products;
    }

    public void parse(String line, Customer c) throws InvalidRowException {
        split(line);
        c.key = key(line);
        c.age = integer(line, SnapshotFormat.AGE, 0, 130);
        c.province = vocabulary(line, SnapshotFormat.PROVINCE, Vocabulary.PROVINCES);
        c.language = vocabulary(line, SnapshotFormat.LANGUAGE, Vocabulary.LANGUAGES);
        c.tenureMonths = integer(line, SnapshotFormat.TENURE, 0, 1500);
        c.segment = segment(line);
        c.holdings = holdings(line);
        c.creditScoreBand = vocabulary(line, SnapshotFormat.CREDIT, Vocabulary.CREDIT_SCORE_BANDS);
        c.creditScoreRank = Vocabulary.CREDIT_SCORE_BANDS.indexOf(c.creditScoreBand);
        c.incomeBand = vocabulary(line, SnapshotFormat.INCOME, Vocabulary.INCOME_BANDS);
        c.incomeRank = Vocabulary.INCOME_BANDS.indexOf(c.incomeBand);
        c.kycStatus = vocabulary(line, SnapshotFormat.KYC, Vocabulary.KYC_STATUSES);
        c.delinquent = flag(line, SnapshotFormat.DELINQUENT);
        c.bankrupt = flag(line, SnapshotFormat.BANKRUPT);
        c.deceased = flag(line, SnapshotFormat.DECEASED);
        c.doNotContact = flag(line, SnapshotFormat.DO_NOT_CONTACT);
        int consent = 0;
        for (int ch = 0; ch < Channel.count(); ch++) {
            if (flag(line, SnapshotFormat.CONSENT + ch)) {
                consent |= 1 << ch;
            }
            c.lastContact[ch] = date(line, SnapshotFormat.LAST_CONTACT + ch);
            c.contacts7d[ch] = integer(line, SnapshotFormat.CONTACTS_7D + ch, 0, 1000);
            c.contacts30d[ch] = integer(line, SnapshotFormat.CONTACTS_30D + ch, 0, 1000);
            if (c.contacts7d[ch] > c.contacts30d[ch]) {
                throw new InvalidRowException(SnapshotFormat.COLUMNS.get(SnapshotFormat.CONTACTS_7D + ch)
                        + " is larger than " + SnapshotFormat.COLUMNS.get(SnapshotFormat.CONTACTS_30D + ch));
            }
        }
        c.consentMask = consent;
        c.lastOfferDate = date(line, SnapshotFormat.LAST_OFFER);
    }

    private void split(String line) throws InvalidRowException {
        int field = 0;
        int start = 0;
        int length = line.length();
        for (int i = 0; i < length; i++) {
            if (line.charAt(i) == ',') {
                if (field == COLUMNS - 1) {
                    throw new InvalidRowException("more than " + COLUMNS + " columns");
                }
                starts[field] = start;
                ends[field] = i;
                field++;
                start = i + 1;
            }
        }
        if (field != COLUMNS - 1) {
            throw new InvalidRowException("expected " + COLUMNS + " columns, found " + (field + 1));
        }
        starts[field] = start;
        ends[field] = length;
    }

    private String key(String line) throws InvalidRowException {
        int s = starts[SnapshotFormat.KEY];
        int e = ends[SnapshotFormat.KEY];
        if (e - s != 32) {
            throw new InvalidRowException("customer_key must be 32 hex characters");
        }
        for (int i = s; i < e; i++) {
            char ch = line.charAt(i);
            if (!((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f'))) {
                throw new InvalidRowException("customer_key must be lower-case hex");
            }
        }
        return line.substring(s, e);
    }

    private int integer(String line, int column, int min, int max) throws InvalidRowException {
        int s = starts[column];
        int e = ends[column];
        if (e == s || e - s > 9) {
            throw invalid(column);
        }
        int n = 0;
        for (int i = s; i < e; i++) {
            char ch = line.charAt(i);
            if (ch < '0' || ch > '9') {
                throw invalid(column);
            }
            n = n * 10 + (ch - '0');
        }
        if (n < min || n > max) {
            throw new InvalidRowException(SnapshotFormat.COLUMNS.get(column) + " " + n + " is outside " + min + ".." + max);
        }
        return n;
    }

    private String vocabulary(String line, int column, List<String> values) throws InvalidRowException {
        int s = starts[column];
        int length = ends[column] - s;
        for (String v : values) {
            if (v.length() == length && line.regionMatches(s, v, 0, length)) {
                return v;
            }
        }
        throw invalid(column);
    }

    private String segment(String line) throws InvalidRowException {
        int s = starts[SnapshotFormat.SEGMENT];
        int e = ends[SnapshotFormat.SEGMENT];
        if (!Vocabulary.isCode(line, s, e)) {
            throw invalid(SnapshotFormat.SEGMENT);
        }
        return line.substring(s, e);
    }

    private long holdings(String line) throws InvalidRowException {
        int s = starts[SnapshotFormat.PRODUCTS];
        int e = ends[SnapshotFormat.PRODUCTS];
        long mask = 0L;
        int tokenStart = s;
        for (int i = s; i <= e; i++) {
            if (i == e || line.charAt(i) == '|') {
                if (i > tokenStart) {
                    if (!Vocabulary.isCode(line, tokenStart, i)) {
                        throw invalid(SnapshotFormat.PRODUCTS);
                    }
                    mask |= products.maskOf(line, tokenStart, i);
                } else if (e > s) {
                    throw new InvalidRowException("products_held has an empty product code");
                }
                tokenStart = i + 1;
            }
        }
        return mask;
    }

    private boolean flag(String line, int column) throws InvalidRowException {
        int s = starts[column];
        if (ends[column] - s == 1) {
            char ch = line.charAt(s);
            if (ch == 'Y') {
                return true;
            }
            if (ch == 'N') {
                return false;
            }
        }
        throw invalid(column);
    }

    private int date(String line, int column) throws InvalidRowException {
        int s = starts[column];
        int e = ends[column];
        if (s == e) {
            return Customer.NO_DATE;
        }
        if (e - s != 10 || line.charAt(s + 4) != '-' || line.charAt(s + 7) != '-') {
            throw invalid(column);
        }
        int year = digits(line, s, s + 4, column);
        int month = digits(line, s + 5, s + 7, column);
        int day = digits(line, s + 8, s + 10, column);
        try {
            return (int) LocalDate.of(year, month, day).toEpochDay();
        } catch (DateTimeException ex) {
            throw invalid(column);
        }
    }

    private static int digits(String line, int s, int e, int column) throws InvalidRowException {
        int n = 0;
        for (int i = s; i < e; i++) {
            char ch = line.charAt(i);
            if (ch < '0' || ch > '9') {
                throw invalid(column);
            }
            n = n * 10 + (ch - '0');
        }
        return n;
    }

    private static InvalidRowException invalid(int column) {
        return new InvalidRowException("invalid " + SnapshotFormat.COLUMNS.get(column));
    }
}
