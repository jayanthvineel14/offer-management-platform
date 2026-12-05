package dev.vineel.offers.domain;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;

/**
 * One field of a product's offer terms, for example a promotional rate with
 * its bounds. {@code options} restricts INTEGER and CHOICE fields to a fixed
 * set of values (such as allowed term lengths).
 */
public record TermField(
        String name,
        String label,
        TermType type,
        boolean required,
        BigDecimal min,
        BigDecimal max,
        int scale,
        String unit,
        List<String> options) {

    public TermField {
        options = options == null ? List.of() : List.copyOf(options);
    }

    public static TermField decimal(String name, String label, String unit, String min, String max, int scale,
                                    boolean required) {
        return new TermField(name, label, TermType.DECIMAL, required, new BigDecimal(min), new BigDecimal(max), scale,
                unit, List.of());
    }

    public static TermField integer(String name, String label, String unit, long min, long max, boolean required) {
        return new TermField(name, label, TermType.INTEGER, required, BigDecimal.valueOf(min), BigDecimal.valueOf(max),
                0, unit, List.of());
    }

    public static TermField integerOptions(String name, String label, String unit, boolean required, int... values) {
        List<String> options = Arrays.stream(values).mapToObj(Integer::toString).toList();
        return new TermField(name, label, TermType.INTEGER, required, null, null, 0, unit, options);
    }

    public static TermField choice(String name, String label, boolean required, String... values) {
        return new TermField(name, label, TermType.CHOICE, required, null, null, 0, null, List.of(values));
    }

    public static TermField bool(String name, String label, boolean required) {
        return new TermField(name, label, TermType.BOOLEAN, required, null, null, 0, null, List.of());
    }
}
