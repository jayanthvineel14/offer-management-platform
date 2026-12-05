package dev.vineel.decisioning.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Assigns a bit to every product code a run refers to, so a customer's
 * holdings fit in one {@code long} and holding checks are mask operations.
 * Codes in the snapshot that no offer mentions are irrelevant to the run and
 * are not tracked.
 */
public final class ProductDictionary {

    public static final int MAX_CODES = 63;

    private final Map<String, Integer> bits = new LinkedHashMap<>();
    private String[] codes = new String[0];
    private boolean frozen;

    /** Returns the mask for code, assigning a new bit while the dictionary is still open. */
    public long maskFor(String code) {
        Integer bit = bits.get(code);
        if (bit == null) {
            if (frozen) {
                return 0L;
            }
            if (bits.size() == MAX_CODES) {
                throw new IllegalArgumentException("a run can refer to at most " + MAX_CODES + " product codes");
            }
            bit = bits.size();
            bits.put(code, bit);
        }
        return 1L << bit;
    }

    public long maskFor(List<String> codes) {
        long mask = 0L;
        for (String code : codes) {
            mask |= maskFor(code);
        }
        return mask;
    }

    /** Stops assigning bits; called once the manifest is compiled. */
    public void freeze() {
        frozen = true;
        codes = bits.keySet().toArray(new String[0]);
    }

    /** Mask of the code at {@code line[start, end)}, or 0 when the code is not tracked. Does not allocate. */
    public long maskOf(CharSequence line, int start, int end) {
        int length = end - start;
        for (int i = 0; i < codes.length; i++) {
            String code = codes[i];
            if (code.length() == length && regionMatches(line, start, code)) {
                return 1L << i;
            }
        }
        return 0L;
    }

    public List<String> codesIn(long mask) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : bits.entrySet()) {
            if ((mask & (1L << e.getValue())) != 0) {
                out.add(e.getKey());
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static boolean regionMatches(CharSequence line, int start, String code) {
        for (int i = 0; i < code.length(); i++) {
            if (line.charAt(start + i) != code.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}
