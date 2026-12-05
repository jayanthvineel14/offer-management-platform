package dev.vineel.decisioning.worker;

import com.sun.net.httpserver.HttpServer;
import dev.vineel.decisioning.engine.DecisionEngine;
import dev.vineel.decisioning.manifest.ManifestException;
import dev.vineel.decisioning.manifest.RunManifest;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Polls offer-service for requested decision runs and executes them against
 * the configured snapshot. Outputs go to {@code <runsDir>/<runId>/}, a volume
 * sync-worker reads audience files from. A run that fails is reported with its
 * reason; offer-service never sees partial outputs because the summary is
 * posted only after every file is complete.
 */
public final class RunWorker {

    private final OfferServiceClient client;
    private final Path snapshot;
    private final Path runsDir;
    private final Duration pollInterval;
    private final DecisionEngine.Options options;
    private volatile boolean stopping;
    private volatile Instant lastPoll = Instant.now();
    private volatile boolean busy;

    public RunWorker(OfferServiceClient client, Path snapshot, Path runsDir, Duration pollInterval,
                     DecisionEngine.Options options) {
        this.client = client;
        this.snapshot = snapshot;
        this.runsDir = runsDir;
        this.pollInterval = pollInterval;
        this.options = options;
    }

    /** Serves GET /healthz: healthy while a run is executing or the poll loop ran within the last few intervals. */
    public HttpServer startHealthServer(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/healthz", exchange -> {
            Duration sincePoll = Duration.between(lastPoll, Instant.now());
            boolean healthy = !stopping && (busy || sincePoll.compareTo(pollInterval.multipliedBy(5).plusSeconds(30)) < 0);
            byte[] body = (healthy ? "{\"status\":\"ok\"}" : "{\"status\":\"stalled\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(healthy ? 200 : 503, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    public void stop() {
        stopping = true;
    }

    public void run() throws InterruptedException {
        Log.info("decision worker started", "snapshot", snapshot, "runs_dir", runsDir,
                "threads", options.threads(), "poll_interval_ms", pollInterval.toMillis());
        while (!stopping) {
            lastPoll = Instant.now();
            Optional<String> runId;
            try {
                runId = client.claim();
            } catch (IOException e) {
                Log.warn("could not poll offer-service", "error", e.getMessage());
                Thread.sleep(pollInterval.toMillis());
                continue;
            }
            if (runId.isEmpty()) {
                Thread.sleep(pollInterval.toMillis());
                continue;
            }
            busy = true;
            try {
                execute(runId.get());
            } finally {
                busy = false;
            }
        }
        Log.info("decision worker stopped");
    }

    void execute(String runId) throws InterruptedException {
        Path out = runsDir.resolve(runId);
        Path history = null;
        Log.info("decision run claimed", "run_id", runId);
        try {
            String manifestJson = client.manifest(runId);
            RunManifest manifest = RunManifest.parse(manifestJson);
            if (!manifest.runId().equals(runId)) {
                throw new ManifestException(List.of("manifest is for run " + manifest.runId()));
            }
            history = Files.createTempFile("history-" + runId, ".csv");
            client.history(runId, history);
            // A previous attempt of this run may have stopped half way; its files are never used.
            deleteTree(out);
            DecisionEngine.Outcome outcome = DecisionEngine.run(manifest, snapshot, history, out, options);
            client.complete(runId, outcome.summaryJson());
            Log.info("decision run completed", "run_id", runId, "rows", outcome.rows(),
                    "contacts", outcome.contacts(), "seconds", outcome.elapsedNanos() / 1e9);
        } catch (IOException | RuntimeException e) {
            Log.error("decision run failed", "run_id", runId, "error", String.valueOf(e.getMessage()));
            try {
                client.fail(runId, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            } catch (IOException reportError) {
                Log.warn("could not report the failure; the run will be claimed again after its lease expires",
                        "run_id", runId, "error", reportError.getMessage());
            }
        } finally {
            if (history != null) {
                try {
                    Files.deleteIfExists(history);
                } catch (IOException ignored) {
                    // A leftover temp file is harmless.
                }
            }
        }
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
