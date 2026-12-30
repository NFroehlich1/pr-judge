package io.github.prjudge.github;

import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static io.github.prjudge.Json.MAPPER;

public final class GitHubApi {
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final URI origin;
    private final AppCredentials app;

    public GitHubApi(URI origin, AppCredentials app) {
        this.origin = origin;
        this.app = app;
    }

    Repository connect(long installation, long repository, String fullName) throws Exception {
        if (installation <= 0 || repository <= 0 ||
                !fullName.matches("[a-zA-Z0-9-]+/[a-zA-Z0-9_.-]+") ||
                fullName.endsWith("/.") || fullName.endsWith("/..")) {
            throw new IllegalArgumentException("Invalid repository");
        }
        var grant = Map.of("repository_ids", List.of(repository),
                "permissions", Map.of("pull_requests", "read", "checks", "write"));
        var result = send("POST", "/app/installations/" + installation + "/access_tokens", grant, app.token());
        String token = result.path("token").asString("");
        if (token.isBlank()) throw new IOException("Missing installation token");
        return new Repository("/repos/" + fullName, token);
    }

    private JsonNode send(String method, String path, Object data, String bearer)
            throws IOException, InterruptedException {
        var body = data == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(MAPPER.writeValueAsBytes(data));
        var request = HttpRequest.newBuilder(origin.resolve(path)).timeout(TIMEOUT)
                .header("Authorization", "Bearer " + bearer)
                .header("Accept", "application/vnd.github+json")
                .header("Content-Type", "application/json")
                .header("X-GitHub-Api-Version", "2026-03-10")
                .method(method, body).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (var stream = response.body()) {
            if (response.statusCode() / 100 != 2) {
                System.err.println("GitHub returned HTTP " + response.statusCode() + " for " + method);
                throw new IOException("GitHub request failed");
            }
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length > MAX_BYTES) throw new IOException("GitHub response too large");
            return MAPPER.readTree(bytes);
        }
    }

    final class Repository {
        private final String prefix;
        private final String token;

        private Repository(String prefix, String token) {
            this.prefix = prefix;
            this.token = token;
        }

        JsonNode get(String path) throws IOException, InterruptedException {
            return send("GET", prefix + path, null, token);
        }

        JsonNode write(String method, String path, Object body) throws IOException, InterruptedException {
            return send(method, prefix + path, body, token);
        }

        void pages(String path, java.util.function.Consumer<JsonNode> consume)
                throws IOException, InterruptedException {
            String separator = path.contains("?") ? "&" : "?";
            for (int page = 1; page <= 31; page++) {
                var results = get(path + separator + "per_page=100&page=" + page);
                if (!results.isArray() || results.size() > 100) throw new IOException("Invalid GitHub page");
                results.forEach(consume);
                if (results.size() < 100) return;
            }
            throw new IOException("Pagination limit exceeded");
        }
    }
}
