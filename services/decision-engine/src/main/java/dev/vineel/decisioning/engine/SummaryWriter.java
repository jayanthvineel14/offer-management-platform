package dev.vineel.decisioning.engine;

import dev.vineel.decisioning.history.ContactHistory;
import dev.vineel.decisioning.json.JsonWriter;
import dev.vineel.decisioning.manifest.ChannelPolicy;
import dev.vineel.decisioning.manifest.RunManifest;
import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.snapshot.SnapshotControl;

import java.util.List;

/**
 * Writes {@code summary.json}: the funnel of every offer by stage and reason,
 * audience sizes per channel and the name, row count and SHA-256 of every
 * output file. It holds no timings or thread counts, so the same inputs always
 * give the same bytes.
 */
final class SummaryWriter {

    static final int FORMAT_VERSION = 1;

    record AudienceFile(String offerId, Channel channel, String file, long rows, String sha256) {
    }

    record FileInfo(String file, long rows, String sha256) {
    }

    private SummaryWriter() {
    }

    static String write(RunPlan plan, SnapshotControl control, String snapshotSha256, long rows, long invalidRows,
                        List<String> invalidSamples, ContactHistory history, FunnelCounts funnel,
                        long[] capDroppedPairs, long[][] capDropped, List<AudienceFile> audiences,
                        FileInfo controlGroup) {
        RunManifest m = plan.manifest;
        JsonWriter w = new JsonWriter();
        w.beginObject()
                .field("formatVersion", FORMAT_VERSION)
                .field("runId", m.runId())
                .field("manifestSha256", m.sha256())
                .field("campaignSalt", m.campaignSalt())
                .field("sendDate", m.sendDate().toString())
                .field("maxOffersPerCustomer", m.maxOffersPerCustomer());

        w.name("contactPolicy").beginObject()
                .field("coolOffDays", m.contactPolicy().coolOffDays())
                .field("globalMax30d", m.contactPolicy().globalMax30d());
        w.name("channels").beginObject();
        for (int ch = 0; ch < Channel.count(); ch++) {
            Channel channel = Channel.byOrdinal(ch);
            ChannelPolicy p = m.contactPolicy().channel(channel);
            w.name(channel.name()).beginObject()
                    .field("minDaysBetween", p.minDaysBetween())
                    .field("max7d", p.max7d())
                    .field("max30d", p.max30d())
                    .endObject();
        }
        w.endObject().endObject();

        w.name("snapshot").beginObject()
                .field("sha256", snapshotSha256)
                .field("asOf", control.asOf().toString())
                .field("rows", rows)
                .field("invalidRows", invalidRows);
        w.name("invalidRowSamples").beginArray();
        for (String sample : invalidSamples) {
            w.value(sample);
        }
        w.endArray().endObject();

        w.name("contactHistory").beginObject()
                .field("events", history.events())
                .field("customers", history.customers())
                .endObject();

        w.name("offers").beginArray();
        for (CompiledOffer o : plan.offers) {
            writeOffer(w, o, funnel, capDroppedPairs[o.index], capDropped[o.index], audiences);
        }
        w.endArray();

        w.name("files").beginObject();
        w.name("audiences").beginArray();
        long contacts = 0;
        for (AudienceFile f : audiences) {
            contacts += f.rows();
            w.beginObject()
                    .field("offerId", f.offerId())
                    .field("channel", f.channel().name())
                    .field("file", f.file())
                    .field("rows", f.rows())
                    .field("sha256", f.sha256())
                    .endObject();
        }
        w.endArray();
        w.name("controlGroup").beginObject()
                .field("file", controlGroup.file())
                .field("rows", controlGroup.rows())
                .field("sha256", controlGroup.sha256())
                .endObject();
        w.endObject();

        w.name("totals").beginObject()
                .field("customers", rows)
                .field("contacts", contacts)
                .field("controlGroupRows", controlGroup.rows())
                .endObject();
        return w.endObject().toJson();
    }

    private static void writeOffer(JsonWriter w, CompiledOffer o, FunnelCounts funnel, long capDroppedPairs,
                                   long[] capDropped, List<AudienceFile> audiences) {
        int i = o.index;
        w.beginObject()
                .field("offerId", o.spec.offerId())
                .field("version", o.spec.version())
                .field("contentHash", o.spec.contentHash())
                .field("productCode", o.spec.productCode())
                .field("priority", o.spec.priority())
                .field("valueScore", o.spec.valueScore())
                .field("audienceCap", o.spec.audienceCap())
                .field("controlGroupPercent", o.spec.controlGroupPercent())
                .field("evaluated", funnel.evaluated[i]);

        w.name("stages").beginArray();
        long remaining = funnel.evaluated[i];
        for (Stage stage : Stage.values()) {
            long dropped = 0;
            w.beginObject().field("stage", stage.name());
            for (ReasonCode r : ReasonCode.of(stage)) {
                dropped += r == ReasonCode.AUDIENCE_CAP ? capDroppedPairs : funnel.dropped[i][r.ordinal()];
            }
            remaining -= dropped;
            w.field("dropped", dropped).field("remaining", remaining);
            w.name("reasons").beginObject();
            for (ReasonCode r : ReasonCode.of(stage)) {
                w.field(r.name(), r == ReasonCode.AUDIENCE_CAP ? capDroppedPairs : funnel.dropped[i][r.ordinal()]);
            }
            w.endObject().endObject();
            if (stage == Stage.ARBITRATION && remaining != funnel.won[i]) {
                throw new IllegalStateException("funnel for offer " + o.spec.offerId() + " does not add up: "
                        + remaining + " remaining after arbitration but " + funnel.won[i] + " won");
            }
        }
        w.endArray();

        w.name("eligibilityClauses").beginArray();
        for (int k = 0; k < o.eligibility.clauseCount(); k++) {
            w.beginObject()
                    .field("clause", o.eligibility.describe(k))
                    .field("failed", funnel.clauseFailures[i][k])
                    .endObject();
        }
        w.endArray();

        w.name("channels").beginArray();
        for (Channel ch : o.channels) {
            long audience = audiences.stream()
                    .filter(a -> a.offerId().equals(o.spec.offerId()) && a.channel() == ch)
                    .mapToLong(AudienceFile::rows)
                    .sum();
            w.beginObject().field("channel", ch.name()).field("audience", audience);
            w.name("dropped").beginObject();
            for (ReasonCode r : ReasonCode.values()) {
                if (!r.channelLevel()) {
                    continue;
                }
                long n = r == ReasonCode.AUDIENCE_CAP ? capDropped[ch.ordinal()]
                        : funnel.channelDropped[i][ch.ordinal()][r.ordinal()];
                w.field(r.name(), n);
            }
            w.endObject().endObject();
        }
        w.endArray();

        w.field("controlGroup", funnel.dropped[i][ReasonCode.CONTROL_GROUP.ordinal()])
                .field("audience", remaining)
                .endObject();
    }
}
