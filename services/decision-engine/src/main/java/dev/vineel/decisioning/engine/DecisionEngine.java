package dev.vineel.decisioning.engine;

import dev.vineel.decisioning.history.ContactHistory;
import dev.vineel.decisioning.manifest.RunManifest;
import dev.vineel.decisioning.model.Channel;
import dev.vineel.decisioning.snapshot.SnapshotControl;
import dev.vineel.decisioning.snapshot.SnapshotFormat;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * Runs a decision over a customer snapshot.
 *
 * <p><b>Phase 1</b> streams the snapshot. A reader thread cuts it into chunks
 * of a fixed number of rows; a pool of worker threads decides each chunk; the
 * calling thread writes chunk results strictly in chunk order. At most
 * {@code 2 * threads} chunks are in flight, so memory stays flat however large
 * the snapshot is. Because chunk boundaries do not depend on the thread count
 * and results are written in input order, every output file is byte-identical
 * for any number of threads.
 *
 * <p><b>Phase 2</b> applies each offer's audience cap. Assignments were
 * spilled to disk with a rank, a hash of the campaign salt, the offer and the
 * customer key. When an offer has more winners than its cap, the cap keeps the
 * lowest ranks: a histogram of the rank's top 16 bits finds the boundary
 * bucket, one extra pass sorts the few rows in it, and a final pass writes the
 * per-channel audience files, again in input order. Capped customers do not
 * fall back to a lower-ranked offer; that would need a second arbitration pass.
 */
public final class DecisionEngine {

    public static final String SUMMARY_FILE = "summary.json";
    public static final String CONTROL_FILE = "control-group.csv";

    private static final CompletableFuture<ChunkResult> END = CompletableFuture.completedFuture(null);
    private static final int HISTOGRAM_BUCKETS = 1 << 16;

    /**
     * @param threads        worker threads deciding chunks
     * @param chunkSize      snapshot rows per chunk
     * @param maxInvalidRows rows that may fail validation before the run is rejected
     */
    public record Options(int threads, int chunkSize, long maxInvalidRows) {

        public Options {
            if (threads < 1 || chunkSize < 1 || maxInvalidRows < 0) {
                throw new IllegalArgumentException("threads and chunkSize must be at least 1, maxInvalidRows at least 0");
            }
        }

        public static Options defaults() {
            return new Options(Runtime.getRuntime().availableProcessors(), 10_000, 0);
        }
    }

    /** What a run produced. The summary is also written to {@code summary.json}. */
    public record Outcome(Path outputDir, String summaryJson, long rows, long invalidRows, long contacts,
                          long elapsedNanos) {
    }

    private DecisionEngine() {
    }

    public static Outcome run(RunManifest manifest, Path snapshot, Path historyFile, Path outputDir, Options options)
            throws IOException {
        long started = System.nanoTime();
        RunPlan plan = RunPlan.compile(manifest);
        SnapshotControl control = SnapshotControl.read(snapshot);
        if (control.asOf().isAfter(manifest.sendDate())) {
            throw new IOException("snapshot is dated " + control.asOf() + ", after the send date " + manifest.sendDate());
        }
        ContactHistory history = historyFile == null ? ContactHistory.empty()
                : ContactHistory.load(historyFile, control.asOf(), manifest.sendDate(), plan.products);
        prepareOutputDir(outputDir);
        Path spillDir = Files.createDirectory(outputDir.resolve(".spill"));
        boolean completed = false;
        try {
            PhaseOne one = new PhaseOne(plan, spillDir, outputDir.resolve(CONTROL_FILE));
            one.run(snapshot, history, options);
            long read = one.rows + one.invalidRows;
            if (read != control.rows()) {
                throw new IOException("snapshot control file expects " + control.rows() + " rows but " + read
                        + " were read; the extract may be incomplete");
            }
            if (one.invalidRows > options.maxInvalidRows()) {
                throw new IOException(one.invalidRows + " snapshot rows failed validation (limit "
                        + options.maxInvalidRows() + "): " + String.join("; ", one.invalidSamples));
            }
            List<SummaryWriter.AudienceFile> audiences = new ArrayList<>();
            long[][] capDropped = new long[plan.offers.length][Channel.count()];
            long[] capDroppedPairs = new long[plan.offers.length];
            for (CompiledOffer offer : plan.offers) {
                audiences.addAll(finalizeOffer(plan, offer, one, outputDir, capDropped, capDroppedPairs));
            }
            String summary = SummaryWriter.write(plan, control, one.snapshotSha256, one.rows, one.invalidRows,
                    one.invalidSamples, history, one.funnel, capDroppedPairs, capDropped, audiences,
                    new SummaryWriter.FileInfo(CONTROL_FILE, one.controlFile.rows(), one.controlFile.sha256()));
            Files.writeString(outputDir.resolve(SUMMARY_FILE), summary, StandardCharsets.UTF_8);
            long contacts = audiences.stream().mapToLong(SummaryWriter.AudienceFile::rows).sum();
            completed = true;
            return new Outcome(outputDir, summary, one.rows, one.invalidRows, contacts, System.nanoTime() - started);
        } finally {
            deleteTree(spillDir);
            if (!completed) {
                deleteTree(outputDir);
            }
        }
    }

    private static void prepareOutputDir(Path dir) throws IOException {
        if (Files.exists(dir)) {
            try (Stream<Path> entries = Files.list(dir)) {
                if (entries.findAny().isPresent()) {
                    throw new IOException("output directory " + dir + " is not empty");
                }
            }
        } else {
            Files.createDirectories(dir);
        }
    }

    /** Streams the snapshot through the worker pool and writes chunk results in order. */
    private static final class PhaseOne {

        final RunPlan plan;
        final Path spillDir;
        final FunnelCounts funnel;
        final BufferedWriter[] spill;
        final int[][] histograms;
        final OutputFile controlFile;
        final List<String> invalidSamples = new ArrayList<>();
        long rows;
        long invalidRows;
        volatile String snapshotSha256;

        PhaseOne(RunPlan plan, Path spillDir, Path controlPath) throws IOException {
            this.plan = plan;
            this.spillDir = spillDir;
            int[] clauses = Arrays.stream(plan.offers).mapToInt(o -> o.eligibility.clauseCount()).toArray();
            this.funnel = new FunnelCounts(plan.offers.length, clauses);
            this.spill = new BufferedWriter[plan.offers.length];
            this.histograms = new int[plan.offers.length][];
            this.controlFile = new OutputFile(controlPath, "customer_key,offer_id");
        }

        void run(Path snapshot, ContactHistory history, Options options) throws IOException {
            BlockingQueue<CompletableFuture<ChunkResult>> pending = new ArrayBlockingQueue<>(options.threads() * 2);
            AtomicInteger threadIds = new AtomicInteger();
            ExecutorService pool = Executors.newFixedThreadPool(options.threads(), r -> {
                Thread t = new Thread(r, "decide-" + threadIds.incrementAndGet());
                t.setDaemon(true);
                return t;
            });
            ThreadLocal<Decisioner> decisioners = ThreadLocal.withInitial(() -> new Decisioner(plan, history));
            Thread reader = new Thread(() -> read(snapshot, options.chunkSize(), pool, decisioners, pending),
                    "snapshot-reader");
            reader.setDaemon(true);
            reader.start();
            try {
                while (true) {
                    CompletableFuture<ChunkResult> next = pending.take();
                    if (next == END) {
                        break;
                    }
                    write(next.join());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while deciding", e);
            } catch (CompletionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof IOException io) {
                    throw io;
                }
                if (cause instanceof RuntimeException re) {
                    throw re;
                }
                throw new IOException(cause);
            } finally {
                reader.interrupt();
                pool.shutdownNow();
                for (BufferedWriter w : spill) {
                    if (w != null) {
                        w.close();
                    }
                }
                controlFile.close();
            }
        }

        private void read(Path snapshot, int chunkSize, ExecutorService pool, ThreadLocal<Decisioner> decisioners,
                          BlockingQueue<CompletableFuture<ChunkResult>> pending) {
            MessageDigest digest = Hashing.sha256();
            try (InputStream file = Files.newInputStream(snapshot);
                 DigestInputStream hashed = new DigestInputStream(file, digest)) {
                InputStream data = snapshot.toString().endsWith(".gz") ? new GZIPInputStream(hashed, 1 << 16) : hashed;
                BufferedReader in = new BufferedReader(new InputStreamReader(data, StandardCharsets.UTF_8), 1 << 20);
                String header = in.readLine();
                if (!SnapshotFormat.HEADER.equals(header)) {
                    throw new IOException("snapshot header does not match the expected columns: " + SnapshotFormat.HEADER);
                }
                long lineNumber = 2;
                String[] lines = new String[chunkSize];
                int n = 0;
                String line;
                while ((line = in.readLine()) != null) {
                    lines[n++] = line;
                    if (n == chunkSize) {
                        submit(lines, n, lineNumber, pool, decisioners, pending);
                        lineNumber += n;
                        lines = new String[chunkSize];
                        n = 0;
                    }
                }
                if (n > 0) {
                    submit(lines, n, lineNumber, pool, decisioners, pending);
                }
                // Hash any bytes the decompressor did not need, so the hash covers the whole file.
                hashed.transferTo(OutputStream.nullOutputStream());
                snapshotSha256 = HexFormat.of().formatHex(digest.digest());
                pending.put(END);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Throwable t) {
                // The writer keeps taking from the queue, so this put cannot block forever.
                try {
                    pending.put(CompletableFuture.failedFuture(t));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private static void submit(String[] lines, int count, long firstLine, ExecutorService pool,
                                   ThreadLocal<Decisioner> decisioners,
                                   BlockingQueue<CompletableFuture<ChunkResult>> pending) throws InterruptedException {
            pending.put(CompletableFuture.supplyAsync(() -> decisioners.get().process(lines, count, firstLine), pool));
        }

        private void write(ChunkResult r) throws IOException {
            rows += r.rows;
            invalidRows += r.invalidRows;
            for (String sample : r.invalidSamples) {
                if (invalidSamples.size() < ChunkResult.MAX_INVALID_SAMPLES) {
                    invalidSamples.add(sample);
                }
            }
            funnel.add(r.funnel);
            controlFile.append(r.control, r.controlRows);
            for (int i = 0; i < r.assignments.length; i++) {
                ChunkResult.Assignments a = r.assignments[i];
                if (a == null) {
                    continue;
                }
                if (spill[i] == null) {
                    spill[i] = Files.newBufferedWriter(spillFile(i), StandardCharsets.US_ASCII);
                    histograms[i] = new int[HISTOGRAM_BUCKETS];
                }
                writeSpill(spill[i], histograms[i], a);
            }
        }

        /** Spill line: 16 hex digits of rank, one hex digit of channel mask, then the audience row. */
        private static void writeSpill(BufferedWriter out, int[] histogram, ChunkResult.Assignments a) throws IOException {
            String rows = a.rows.toString();
            int pos = 0;
            char[] prefix = new char[18];
            prefix[16] = ',';
            for (int k = 0; k < a.size; k++) {
                long rank = a.ranks[k];
                histogram[(int) (rank >>> 48)]++;
                for (int d = 15; d >= 0; d--) {
                    prefix[15 - d] = Character.forDigit((int) ((rank >>> (d * 4)) & 0xf), 16);
                }
                prefix[17] = Character.forDigit(a.masks[k], 16);
                out.write(prefix);
                out.write(',');
                int end = rows.indexOf('\n', pos);
                out.write(rows, pos, end - pos + 1);
                pos = end + 1;
            }
        }

        Path spillFile(int offer) {
            return spillDir.resolve("offer-" + offer + ".spill");
        }
    }

    /** Applies the audience cap to one offer and writes its per-channel audience files. */
    private static List<SummaryWriter.AudienceFile> finalizeOffer(RunPlan plan, CompiledOffer offer, PhaseOne one,
                                                                  Path outputDir, long[][] capDropped,
                                                                  long[] capDroppedPairs) throws IOException {
        int i = offer.index;
        long won = one.funnel.won[i];
        long cap = offer.spec.audienceCap();
        Cutoff cutoff = won > cap ? cutoff(one.spillFile(i), one.histograms[i], cap) : null;
        capDroppedPairs[i] = Math.max(0, won - cap);

        StringBuilder header = new StringBuilder("customer_key");
        for (int field : offer.personalization) {
            header.append(',').append(RunPlan.PERSONALIZATION_COLUMNS.get(field));
        }
        OutputFile[] files = new OutputFile[Channel.count()];
        List<SummaryWriter.AudienceFile> out = new ArrayList<>();
        try {
            for (Channel ch : offer.channels) {
                String name = "audience-" + offer.spec.offerId() + "-" + ch.name() + ".csv";
                files[ch.ordinal()] = new OutputFile(outputDir.resolve(name), header.toString());
            }
            if (won > 0) {
                try (BufferedReader in = Files.newBufferedReader(one.spillFile(i), StandardCharsets.US_ASCII)) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        long rank = Long.parseUnsignedLong(line, 0, 16, 16);
                        int mask = Character.digit(line.charAt(17), 16);
                        boolean keep = cutoff == null || cutoff.keeps(rank, line);
                        for (Channel ch : offer.channels) {
                            if ((mask & ch.bit()) == 0) {
                                continue;
                            }
                            if (keep) {
                                files[ch.ordinal()].appendRow(line.substring(19));
                            } else {
                                capDropped[i][ch.ordinal()]++;
                            }
                        }
                    }
                }
            }
        } finally {
            for (OutputFile f : files) {
                if (f != null) {
                    f.close();
                }
            }
        }
        for (Channel ch : offer.channels) {
            OutputFile f = files[ch.ordinal()];
            out.add(new SummaryWriter.AudienceFile(offer.spec.offerId(), ch, f.path.getFileName().toString(),
                    f.rows(), f.sha256()));
        }
        return out;
    }

    /** The last row kept under a cap, in (unsigned rank, customer key) order. */
    private record Cutoff(int bucket, long rank, String key) {

        boolean keeps(long rowRank, String spillLine) {
            int rowBucket = (int) (rowRank >>> 48);
            if (rowBucket != bucket) {
                return rowBucket < bucket;
            }
            int byRank = Long.compareUnsigned(rowRank, rank);
            if (byRank != 0) {
                return byRank < 0;
            }
            return keyOf(spillLine).compareTo(key) <= 0;
        }
    }

    private static Cutoff cutoff(Path spill, int[] histogram, long cap) throws IOException {
        long before = 0;
        int bucket = 0;
        while (before + histogram[bucket] < cap) {
            before += histogram[bucket];
            bucket++;
        }
        int needed = (int) (cap - before);
        List<long[]> ranks = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        try (BufferedReader in = Files.newBufferedReader(spill, StandardCharsets.US_ASCII)) {
            String line;
            while ((line = in.readLine()) != null) {
                long rank = Long.parseUnsignedLong(line, 0, 16, 16);
                if ((int) (rank >>> 48) == bucket) {
                    ranks.add(new long[] {rank, keys.size()});
                    keys.add(keyOf(line));
                }
            }
        }
        ranks.sort(Comparator.<long[]>comparingLong(r -> r[0] ^ Long.MIN_VALUE)
                .thenComparing(r -> keys.get((int) r[1])));
        long[] last = ranks.get(needed - 1);
        return new Cutoff(bucket, last[0], keys.get((int) last[1]));
    }

    private static String keyOf(String spillLine) {
        int end = spillLine.indexOf(',', 19);
        return spillLine.substring(19, end < 0 ? spillLine.length() : end);
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }
}
