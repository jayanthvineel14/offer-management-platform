package dev.vineel.decisioning.cli;

import com.sun.net.httpserver.HttpServer;
import dev.vineel.decisioning.engine.DecisionEngine;
import dev.vineel.decisioning.json.JsonWriter;
import dev.vineel.decisioning.manifest.ManifestException;
import dev.vineel.decisioning.manifest.RunManifest;
import dev.vineel.decisioning.snapshot.SnapshotFormat;
import dev.vineel.decisioning.snapshot.SnapshotGenerator;
import dev.vineel.decisioning.worker.Log;
import dev.vineel.decisioning.worker.OfferServiceClient;
import dev.vineel.decisioning.worker.RunWorker;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Set;

/**
 * Command line entry point.
 *
 * <pre>
 * decision-engine run      --manifest m.json --snapshot customers.csv.gz --out DIR
 *                          [--history h.csv] [--threads N] [--chunk-size N] [--max-invalid-rows N]
 * decision-engine generate --customers N --out customers.csv.gz [--seed S] [--as-of yyyy-mm-dd]
 * decision-engine worker   --offer-service URL --snapshot FILE --runs-dir DIR
 *                          [--threads N] [--poll-seconds N] [--port N] [--generate-customers N] [--seed S]
 * </pre>
 *
 * Exit codes: 0 success, 1 run failed, 2 invalid arguments or manifest.
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        if (args.length == 0) {
            usage("a command is required");
            return;
        }
        try {
            switch (args[0]) {
                case "run" -> run(args);
                case "generate" -> generate(args);
                case "worker" -> worker(args);
                default -> usage("unknown command " + args[0]);
            }
        } catch (IllegalArgumentException e) {
            usage(e.getMessage());
        } catch (ManifestException e) {
            System.err.println("Invalid manifest:");
            e.problems().forEach(p -> System.err.println("  " + p));
            System.exit(2);
        } catch (IOException e) {
            System.err.println("Run failed: " + e.getMessage());
            System.exit(1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.exit(1);
        }
    }

    private static void run(String[] args) throws IOException {
        Args a = new Args(args, 1, Set.of("manifest", "snapshot", "history", "out", "threads", "chunk-size",
                "max-invalid-rows"));
        RunManifest manifest = RunManifest.parse(Files.readString(Path.of(a.required("manifest")), StandardCharsets.UTF_8));
        String history = a.optional("history", null);
        DecisionEngine.Options defaults = DecisionEngine.Options.defaults();
        DecisionEngine.Options options = new DecisionEngine.Options(
                (int) a.number("threads", defaults.threads(), 1),
                (int) a.number("chunk-size", defaults.chunkSize(), 1),
                a.number("max-invalid-rows", defaults.maxInvalidRows(), 0));
        DecisionEngine.Outcome outcome = DecisionEngine.run(manifest, Path.of(a.required("snapshot")),
                history == null ? null : Path.of(history), Path.of(a.required("out")), options);
        double seconds = outcome.elapsedNanos() / 1e9;
        JsonWriter metrics = new JsonWriter().beginObject()
                .field("rows", outcome.rows())
                .field("invalidRows", outcome.invalidRows())
                .field("contacts", outcome.contacts())
                .field("threads", options.threads())
                .field("cpus", Runtime.getRuntime().availableProcessors())
                .field("seconds", new java.math.BigDecimal(seconds).setScale(2, java.math.RoundingMode.HALF_UP))
                .field("rowsPerSecond", Math.round(outcome.rows() / seconds))
                .field("maxHeapMiB", ProcessMemory.maxHeapMiB())
                .field("peakHeapMiB", ProcessMemory.peakHeapMiB())
                .field("peakRssMiB", ProcessMemory.peakRssMiB())
                .field("output", outcome.outputDir().toString())
                .endObject();
        System.out.print(metrics.toJson());
    }

    private static void generate(String[] args) throws IOException {
        Args a = new Args(args, 1, Set.of("customers", "out", "seed", "as-of"));
        long customers = a.number("customers", 0, 1);
        Path out = Path.of(a.required("out"));
        LocalDate asOf = a.date("as-of", LocalDate.now().minusDays(1));
        long seed = a.number("seed", 42, Long.MIN_VALUE);
        long started = System.nanoTime();
        SnapshotGenerator.generate(out, customers, seed, asOf);
        System.out.printf("Wrote %d customers to %s (control file %s) in %.1f s%n", customers, out,
                SnapshotFormat.controlFileFor(out.toString()), (System.nanoTime() - started) / 1e9);
    }

    private static void worker(String[] args) throws IOException, InterruptedException {
        Args a = new Args(args, 1, Set.of("offer-service", "snapshot", "runs-dir", "threads", "poll-seconds", "port",
                "generate-customers", "seed"));
        Path snapshot = Path.of(a.required("snapshot"));
        Path runsDir = Path.of(a.required("runs-dir"));
        Files.createDirectories(runsDir);
        long generate = a.number("generate-customers", 0, 0);
        if (generate > 0 && !Files.exists(snapshot)) {
            LocalDate asOf = LocalDate.now().minusDays(1);
            Log.info("no snapshot found; generating a synthetic one", "customers", generate, "as_of", asOf);
            SnapshotGenerator.generate(snapshot, generate, a.number("seed", 42, Long.MIN_VALUE), asOf);
        }
        DecisionEngine.Options defaults = DecisionEngine.Options.defaults();
        DecisionEngine.Options options = new DecisionEngine.Options(
                (int) a.number("threads", defaults.threads(), 1), defaults.chunkSize(), defaults.maxInvalidRows());
        RunWorker worker = new RunWorker(
                new OfferServiceClient(a.required("offer-service"), Duration.ofSeconds(30)),
                snapshot, runsDir, Duration.ofSeconds(a.number("poll-seconds", 2, 1)), options);
        HttpServer health = worker.startHealthServer((int) a.number("port", 8083, 1));
        Thread main = Thread.currentThread();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            worker.stop();
            main.interrupt();
        }));
        try {
            worker.run();
        } catch (InterruptedException e) {
            Log.info("decision worker interrupted; a run in progress will be claimed again after its lease expires");
        } finally {
            health.stop(0);
        }
    }

    private static void usage(String problem) {
        System.err.println("decision-engine: " + problem);
        System.err.println("""
                Usage:
                  decision-engine run --manifest FILE --snapshot FILE --out DIR [--history FILE]
                                      [--threads N] [--chunk-size N] [--max-invalid-rows N]
                  decision-engine generate --customers N --out FILE [--seed S] [--as-of yyyy-mm-dd]
                  decision-engine worker --offer-service URL --snapshot FILE --runs-dir DIR
                                      [--threads N] [--poll-seconds N] [--port N] [--generate-customers N] [--seed S]""");
        System.exit(2);
    }
}
