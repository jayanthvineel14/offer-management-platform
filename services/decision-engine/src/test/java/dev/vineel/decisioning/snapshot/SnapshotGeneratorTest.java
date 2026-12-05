package dev.vineel.decisioning.snapshot;

import dev.vineel.decisioning.TestSupport;
import dev.vineel.decisioning.model.Customer;
import dev.vineel.decisioning.model.ProductDictionary;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SnapshotGeneratorTest {

    private static final LocalDate AS_OF = LocalDate.of(2026, 3, 30);

    @Test
    void sameSeedGivesTheSameFileAndADifferentSeedDoesNot() throws IOException {
        Path dir = TestSupport.tempDir();
        try {
            SnapshotGenerator.generate(dir.resolve("a.csv.gz"), 2_000, 11, AS_OF);
            SnapshotGenerator.generate(dir.resolve("b.csv.gz"), 2_000, 11, AS_OF);
            SnapshotGenerator.generate(dir.resolve("c.csv.gz"), 2_000, 12, AS_OF);
            byte[] a = Files.readAllBytes(dir.resolve("a.csv.gz"));
            assertTrue(Arrays.equals(a, Files.readAllBytes(dir.resolve("b.csv.gz"))));
            assertFalse(Arrays.equals(a, Files.readAllBytes(dir.resolve("c.csv.gz"))));
            assertEquals(new SnapshotControl(AS_OF, 2_000), SnapshotControl.read(dir.resolve("a.csv.gz")));
        } finally {
            TestSupport.delete(dir);
        }
    }

    @Test
    void everyGeneratedRowIsValidAndKeysAreUnique() throws Exception {
        Path dir = TestSupport.tempDir();
        try {
            Path file = dir.resolve("customers.csv.gz");
            SnapshotGenerator.generate(file, 20_000, 3, AS_OF);
            CustomerParser parser = new CustomerParser(new ProductDictionary());
            Customer c = new Customer();
            Set<String> keys = new HashSet<>();
            Set<String> provinces = new HashSet<>();
            int minors = 0;
            int rows = 0;
            try (BufferedReader in = new BufferedReader(new InputStreamReader(
                    new GZIPInputStream(Files.newInputStream(file)), StandardCharsets.UTF_8))) {
                assertEquals(SnapshotFormat.HEADER, in.readLine());
                String line;
                while ((line = in.readLine()) != null) {
                    parser.parse(line, c);
                    rows++;
                    keys.add(c.key);
                    provinces.add(c.province);
                    if (c.age < 18) {
                        minors++;
                    }
                    assertTrue(c.age >= 16 && c.age <= 95, "age " + c.age);
                    assertTrue(c.tenureMonths <= Math.max(0, (c.age - 16) * 12), "tenure longer than the customer's adult life");
                }
            }
            assertEquals(20_000, rows);
            assertEquals(20_000, keys.size());
            assertTrue(provinces.size() >= 10, "provinces " + provinces);
            assertTrue(minors > 0, "some customers are under 18 so the minimum-age check has work to do");
        } finally {
            TestSupport.delete(dir);
        }
    }
}
