package dev.vineel.decisioning.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Everything one chunk of snapshot rows produced, waiting to be written in input order. */
final class ChunkResult {

    static final int MAX_INVALID_SAMPLES = 20;

    final FunnelCounts funnel;
    final Assignments[] assignments;
    final StringBuilder control = new StringBuilder();
    long controlRows;
    long rows;
    long invalidRows;
    final List<String> invalidSamples = new ArrayList<>();

    ChunkResult(FunnelCounts funnel, int offers) {
        this.funnel = funnel;
        this.assignments = new Assignments[offers];
    }

    Assignments assignmentsFor(int offer) {
        Assignments a = assignments[offer];
        if (a == null) {
            a = new Assignments();
            assignments[offer] = a;
        }
        return a;
    }

    void invalid(long lineNumber, String message) {
        invalidRows++;
        if (invalidSamples.size() < MAX_INVALID_SAMPLES) {
            invalidSamples.add("line " + lineNumber + ": " + message);
        }
    }

    /** Assignments of one offer in this chunk: audience row text plus the rank and channels of each row. */
    static final class Assignments {
        final StringBuilder rows = new StringBuilder();
        long[] ranks = new long[64];
        byte[] masks = new byte[64];
        int size;

        void add(long rank, int channelMask) {
            if (size == ranks.length) {
                ranks = Arrays.copyOf(ranks, size * 2);
                masks = Arrays.copyOf(masks, size * 2);
            }
            ranks[size] = rank;
            masks[size] = (byte) channelMask;
            size++;
        }
    }
}
