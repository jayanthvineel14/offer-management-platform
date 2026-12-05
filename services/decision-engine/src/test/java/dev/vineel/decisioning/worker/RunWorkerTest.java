package dev.vineel.decisioning.worker;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.vineel.decisioning.TestSupport;
import dev.vineel.decisioning.engine.DecisionEngine;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the worker against a fake offer-service on a local port, using the
 * golden dataset, so the claim / manifest / history / result exchange is
 * covered end to end without the real service.
 */
class RunWorkerTest {

    private static final String RUN_ID = "golden-run";
    private static final DecisionEngine.Options OPTIONS = new DecisionEngine.Options(2, 4, 1);

    /** Serves the internal decision-run API from fixed content and records what the worker reports. */
    private static final class FakeOfferService implements AutoCloseable {
        final HttpServer server;
        final Deque<String> claimable = new ArrayDeque<>();
        final List<String> results = new CopyOnWriteArrayList<>();
        final List<String> failures = new CopyOnWriteArrayList<>();
        volatile String manifest;

        FakeOfferService() throws IOException {
            manifest = Files.readString(TestSupport.resource("golden/manifest.json"));
            byte[] history = Files.readAllBytes(TestSupport.resource("golden/history.csv"));
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/decision-runs/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if (path.endsWith("/claim")) {
                    String next;
                    synchronized (claimable) {
                        next = claimable.poll();
                    }
                    if (next == null) {
                        respond(exchange, 204, new byte[0]);
                    } else {
                        respond(exchange, 200, ("{\"runId\":\"" + next + "\"}").getBytes(StandardCharsets.UTF_8));
                    }
                } else if (path.endsWith("/manifest")) {
                    respond(exchange, 200, manifest.getBytes(StandardCharsets.UTF_8));
                } else if (path.endsWith("/history")) {
                    respond(exchange, 200, history);
                } else if (path.endsWith("/result")) {
                    results.add(body);
                    respond(exchange, 200, "{}".getBytes(StandardCharsets.UTF_8));
                } else if (path.endsWith("/fail")) {
                    failures.add(body);
                    respond(exchange, 200, "{}".getBytes(StandardCharsets.UTF_8));
                } else {
                    respond(exchange, 404, new byte[0]);
                }
            });
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private static void respond(HttpExchange exchange, int status, byte[] body) throws IOException {
            exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private static RunWorker worker(FakeOfferService service, Path snapshot, Path runsDir) {
        return new RunWorker(new OfferServiceClient(service.url(), Duration.ofSeconds(5)), snapshot, runsDir,
                Duration.ofMillis(20), OPTIONS);
    }

    private static Path snapshot() {
        return TestSupport.resource("golden/customers.csv");
    }

    @Test
    void aClaimedRunIsDecidedAndItsSummaryReported() throws Exception {
        Path runs = TestSupport.tempDir();
        try (FakeOfferService service = new FakeOfferService()) {
            service.claimable.add(RUN_ID);
            RunWorker worker = worker(service, snapshot(), runs);
            Thread thread = new Thread(() -> {
                try {
                    worker.run();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            thread.start();
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (service.results.isEmpty() && service.failures.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            worker.stop();
            thread.join(5_000);

            assertFalse(thread.isAlive());
            assertEquals(List.of(), service.failures);
            assertEquals(1, service.results.size());
            Path expected = TestSupport.resource("golden/expected");
            assertEquals(Files.readString(expected.resolve(DecisionEngine.SUMMARY_FILE)), service.results.get(0));
            Path out = runs.resolve(RUN_ID);
            assertEquals(TestSupport.fileNames(expected), TestSupport.fileNames(out));
            for (String name : TestSupport.fileNames(expected)) {
                assertEquals(-1L, Files.mismatch(expected.resolve(name), out.resolve(name)), name);
            }
        } finally {
            TestSupport.delete(runs);
        }
    }

    @Test
    void filesLeftByAnEarlierAttemptAreReplaced() throws Exception {
        Path runs = TestSupport.tempDir();
        try (FakeOfferService service = new FakeOfferService()) {
            Path out = Files.createDirectories(runs.resolve(RUN_ID));
            Files.writeString(out.resolve("audience-stale-EMAIL.csv"), "half written\n");

            worker(service, snapshot(), runs).execute(RUN_ID);

            assertEquals(1, service.results.size());
            assertFalse(Files.exists(out.resolve("audience-stale-EMAIL.csv")));
            assertEquals(TestSupport.fileNames(TestSupport.resource("golden/expected")), TestSupport.fileNames(out));
        } finally {
            TestSupport.delete(runs);
        }
    }

    @Test
    void aManifestForAnotherRunIsReportedAsAFailure() throws Exception {
        Path runs = TestSupport.tempDir();
        try (FakeOfferService service = new FakeOfferService()) {
            worker(service, snapshot(), runs).execute("another-run");

            assertEquals(List.of(), service.results);
            assertEquals(1, service.failures.size());
            assertTrue(service.failures.get(0).contains("manifest is for run golden-run"), service.failures.get(0));
            assertFalse(Files.exists(runs.resolve("another-run")));
        } finally {
            TestSupport.delete(runs);
        }
    }

    @Test
    void aMissingSnapshotFailsTheRunWithoutReportingAResult() throws Exception {
        Path runs = TestSupport.tempDir();
        try (FakeOfferService service = new FakeOfferService()) {
            worker(service, runs.resolve("missing.csv.gz"), runs).execute(RUN_ID);

            assertEquals(List.of(), service.results);
            assertEquals(1, service.failures.size());
            assertTrue(service.failures.get(0).contains("missing.csv.gz"), service.failures.get(0));
        } finally {
            TestSupport.delete(runs);
        }
    }

    @Test
    void aRunIdThatIsNotAPlainIdentifierIsRefusedAtClaim() throws Exception {
        try (FakeOfferService service = new FakeOfferService()) {
            service.claimable.add("../outside");
            OfferServiceClient client = new OfferServiceClient(service.url(), Duration.ofSeconds(5));

            IOException error = assertThrows(IOException.class, client::claim);

            assertTrue(error.getMessage().contains("not a plain identifier"), error.getMessage());
        }
    }

    @Test
    void healthReportsOkWhilePollingAndUnavailableAfterStop() throws Exception {
        try (FakeOfferService service = new FakeOfferService()) {
            RunWorker worker = worker(service, snapshot(), Path.of("unused"));
            HttpServer health = worker.startHealthServer(0);
            try {
                HttpClient http = HttpClient.newHttpClient();
                URI uri = URI.create("http://127.0.0.1:" + health.getAddress().getPort() + "/healthz");
                HttpResponse<String> ok = http.send(HttpRequest.newBuilder(uri).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(200, ok.statusCode());
                assertEquals("{\"status\":\"ok\"}", ok.body());

                worker.stop();
                HttpResponse<String> stopped = http.send(HttpRequest.newBuilder(uri).build(),
                        HttpResponse.BodyHandlers.ofString());
                assertEquals(503, stopped.statusCode());
            } finally {
                health.stop(0);
            }
        }
    }
}
