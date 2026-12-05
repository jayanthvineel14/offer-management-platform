package dev.vineel.decisioning.worker;

import dev.vineel.decisioning.json.Json;
import dev.vineel.decisioning.json.JsonException;
import dev.vineel.decisioning.json.JsonValue;
import dev.vineel.decisioning.json.JsonWriter;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Pattern;

/** Client for offer-service's internal decision-run API. */
public final class OfferServiceClient {

    /** Run ids become directory names under the runs directory, so only plain identifiers are accepted. */
    private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,63}");

    private final String baseUrl;
    private final HttpClient http;
    private final Duration timeout;

    public OfferServiceClient(String baseUrl, Duration timeout) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.timeout = timeout;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    /** Claims the oldest requested run. Empty when there is nothing to do. */
    public Optional<String> claim() throws IOException, InterruptedException {
        HttpResponse<String> response = send(post("/internal/decision-runs/claim", ""), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 204) {
            return Optional.empty();
        }
        expectOk(response.statusCode(), "claim a run", response.body());
        String runId;
        try {
            runId = JsonValue.root(Json.parse(response.body())).field("runId").asString();
        } catch (JsonException e) {
            throw new IOException("offer-service sent an unreadable claim: " + e.getMessage(), e);
        }
        if (!RUN_ID.matcher(runId).matches()) {
            throw new IOException("offer-service returned a run id that is not a plain identifier: " + runId);
        }
        return Optional.of(runId);
    }

    /** The manifest exactly as offer-service stored it; its SHA-256 must match the run's. */
    public String manifest(String runId) throws IOException, InterruptedException {
        HttpResponse<byte[]> response = send(get("/internal/decision-runs/" + runId + "/manifest"),
                HttpResponse.BodyHandlers.ofByteArray());
        expectOk(response.statusCode(), "fetch the manifest", "");
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    public void history(String runId, Path target) throws IOException, InterruptedException {
        HttpResponse<Path> response = send(get("/internal/decision-runs/" + runId + "/history"),
                HttpResponse.BodyHandlers.ofFile(target));
        expectOk(response.statusCode(), "fetch the contact history", "");
    }

    public void complete(String runId, String summaryJson) throws IOException, InterruptedException {
        HttpResponse<String> response = send(post("/internal/decision-runs/" + runId + "/result", summaryJson),
                HttpResponse.BodyHandlers.ofString());
        expectOk(response.statusCode(), "report the result", response.body());
    }

    public void fail(String runId, String reason) throws IOException, InterruptedException {
        StringBuilder body = new StringBuilder("{\"reason\":");
        JsonWriter.quote(body, reason.length() > 1000 ? reason.substring(0, 1000) : reason);
        body.append('}');
        HttpResponse<String> response = send(post("/internal/decision-runs/" + runId + "/fail", body.toString()),
                HttpResponse.BodyHandlers.ofString());
        expectOk(response.statusCode(), "report the failure", response.body());
    }

    private HttpRequest get(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(timeout).GET().build();
    }

    private HttpRequest post(String path, String json) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .build();
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
            throws IOException, InterruptedException {
        return http.send(request, handler);
    }

    private static void expectOk(int status, String action, String body) throws IOException {
        if (status / 100 != 2) {
            String snippet = body.length() > 300 ? body.substring(0, 300) : body;
            throw new IOException("offer-service refused to " + action + ": HTTP " + status + " " + snippet);
        }
    }
}
