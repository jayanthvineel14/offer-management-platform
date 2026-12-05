package dev.vineel.decisioning.engine;

import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The holdout is a pure function of campaign salt and customer key, so it is
 * the same on every run, every machine and every thread count.
 */
class HoldoutTest {

    private static int bucket(String salt, String key) {
        return (int) Long.remainderUnsigned(Hashing.sha256Prefix(salt + ":" + key), 10_000);
    }

    private static String randomKey(SplittableRandom random) {
        return String.format("%016x%016x", random.nextLong(), random.nextLong());
    }

    @Test
    void theSameKeyAndSaltAlwaysGiveTheSameBucket() {
        assertEquals(bucket("spring-2026", "0123456789abcdef0123456789abcdef"),
                bucket("spring-2026", "0123456789abcdef0123456789abcdef"));
        assertEquals(Hashing.sha256Prefix("spring-2026:0123456789abcdef0123456789abcdef"),
                Hashing.sha256Prefix("spring-2026:0123456789abcdef0123456789abcdef"));
    }

    @Test
    void theHeldOutShareMatchesThePercentage() {
        SplittableRandom random = new SplittableRandom(1);
        int n = 100_000;
        int five = 0;
        int ten = 0;
        int nestedViolations = 0;
        for (int i = 0; i < n; i++) {
            int b = bucket("spring-2026", randomKey(random));
            boolean inFive = b < 500;
            boolean inTen = b < 1_000;
            five += inFive ? 1 : 0;
            ten += inTen ? 1 : 0;
            if (inFive && !inTen) {
                nestedViolations++;
            }
        }
        assertTrue(five > 4_600 && five < 5_400, "5% of 100k: " + five);
        assertTrue(ten > 9_500 && ten < 10_500, "10% of 100k: " + ten);
        assertEquals(0, nestedViolations, "a 5% control group sits inside a 10% one for the same campaign");
    }

    @Test
    void aNewCampaignSaltDrawsANewControlGroup() {
        SplittableRandom random = new SplittableRandom(2);
        int both = 0;
        int first = 0;
        for (int i = 0; i < 50_000; i++) {
            String key = randomKey(random);
            boolean a = bucket("spring-2026", key) < 1_000;
            boolean b = bucket("summer-2026", key) < 1_000;
            first += a ? 1 : 0;
            both += a && b ? 1 : 0;
        }
        assertTrue(both < first / 5, "overlap between salts should be about 10% of the group, was " + both + " of " + first);
    }

    @Test
    void mixSpreadsNeighbouringValues() {
        assertTrue(Hashing.mix64(1) != Hashing.mix64(2));
        assertEquals(Hashing.mix64(42), Hashing.mix64(42));
        assertTrue(Long.bitCount(Hashing.mix64(1) ^ Hashing.mix64(2)) > 16);
    }
}
