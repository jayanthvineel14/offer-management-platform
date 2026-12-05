package dev.vineel.decisioning.engine;

import dev.vineel.decisioning.model.Channel;

/**
 * Per-offer counters for one chunk of customers. Chunks are merged by
 * addition, so the totals do not depend on how the input was split or how
 * many threads ran.
 */
final class FunnelCounts {

    final long[] evaluated;
    /** [offer][reason]: customer-offer pairs dropped. */
    final long[][] dropped;
    /** [offer][clause]: pairs removed by each top-level eligibility clause. */
    final long[][] clauseFailures;
    /** [offer][channel][reason]: single channels dropped by channel-level reasons. */
    final long[][][] channelDropped;
    /** [offer][channel]: channels assigned by arbitration, before the audience cap. */
    final long[][] assigned;
    /** [offer]: pairs that won at least one channel, before the audience cap. */
    final long[] won;

    FunnelCounts(int offers, int[] clauses) {
        evaluated = new long[offers];
        dropped = new long[offers][ReasonCode.count()];
        clauseFailures = new long[offers][];
        for (int i = 0; i < offers; i++) {
            clauseFailures[i] = new long[clauses[i]];
        }
        channelDropped = new long[offers][Channel.count()][ReasonCode.count()];
        assigned = new long[offers][Channel.count()];
        won = new long[offers];
    }

    void add(FunnelCounts o) {
        for (int i = 0; i < evaluated.length; i++) {
            evaluated[i] += o.evaluated[i];
            won[i] += o.won[i];
            for (int r = 0; r < ReasonCode.count(); r++) {
                dropped[i][r] += o.dropped[i][r];
            }
            for (int k = 0; k < clauseFailures[i].length; k++) {
                clauseFailures[i][k] += o.clauseFailures[i][k];
            }
            for (int ch = 0; ch < Channel.count(); ch++) {
                assigned[i][ch] += o.assigned[i][ch];
                for (int r = 0; r < ReasonCode.count(); r++) {
                    channelDropped[i][ch][r] += o.channelDropped[i][ch][r];
                }
            }
        }
    }
}
