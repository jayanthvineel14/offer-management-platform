package dev.vineel.offers.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CanonicalJsonTest {

    @Test
    void sortsKeysAndOmitsWhitespace() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("b", 1);
        m.put("a", List.of("x", "y"));
        m.put("c", Map.of("z", true, "y", false));
        assertEquals("{\"a\":[\"x\",\"y\"],\"b\":1,\"c\":{\"y\":false,\"z\":true}}", CanonicalJson.write(m));
    }

    @Test
    void insertionOrderDoesNotMatter() {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("name", "Offer");
        first.put("discount", new BigDecimal("10"));
        Map<String, Object> second = new HashMap<>();
        second.put("discount", new BigDecimal("10.00"));
        second.put("name", "Offer");
        assertEquals(CanonicalJson.write(first), CanonicalJson.write(second));
    }

    @Test
    void normalizesDecimals() {
        assertEquals("10", CanonicalJson.write(new BigDecimal("10.000")));
        assertEquals("12.5", CanonicalJson.write(new BigDecimal("12.50")));
        assertEquals("100", CanonicalJson.write(new BigDecimal("1E+2")));
        assertEquals("0", CanonicalJson.write(new BigDecimal("0.00")));
        assertEquals("-0.25", CanonicalJson.write(new BigDecimal("-0.250")));
    }

    @Test
    void escapesStrings() {
        assertEquals("\"a\\\"b\\\\c\\n\\t\\u0001\"", CanonicalJson.write("a\"b\\c\n\t\u0001"));
        assertEquals("\"café\"", CanonicalJson.write("café"));
    }

    @Test
    void writesNullsEnumsAndDates() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", OfferStatus.LIVE);
        m.put("start", LocalDate.of(2026, 4, 1));
        m.put("missing", null);
        assertEquals("{\"missing\":null,\"start\":\"2026-04-01\",\"status\":\"LIVE\"}", CanonicalJson.write(m));
        assertEquals("[1,null,2]", CanonicalJson.write(Arrays.asList(1, null, 2L)));
    }

    @Test
    void rejectsFloatingPointAndUnknownTypes() {
        assertThrows(IllegalArgumentException.class, () -> CanonicalJson.write(1.5d));
        assertThrows(IllegalArgumentException.class, () -> CanonicalJson.write(new Object()));
        assertThrows(IllegalArgumentException.class, () -> CanonicalJson.write(Map.of(1, "x")));
    }
}
