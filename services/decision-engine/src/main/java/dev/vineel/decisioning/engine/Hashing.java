package dev.vineel.decisioning.engine;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Hash functions with fixed, documented definitions so results can be reproduced outside the engine. */
public final class Hashing {

    private Hashing() {
    }

    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** First 8 bytes of SHA-256(text) as a big-endian long. */
    public static long sha256Prefix(String text) {
        return prefix(sha256().digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    static long prefix(byte[] digest) {
        long h = 0;
        for (int i = 0; i < 8; i++) {
            h = (h << 8) | (digest[i] & 0xffL);
        }
        return h;
    }

    /** SplitMix64 finaliser: spreads the bits of x so related inputs give unrelated outputs. */
    public static long mix64(long x) {
        long z = x;
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
}
