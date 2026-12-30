package io.github.prjudge.github;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.concurrent.*;
import java.util.stream.IntStream;

import static io.github.prjudge.Json.MAPPER;

public final class WebhookServer implements AutoCloseable {
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int RECENT_DELIVERIES = 2048;
    private final LinkedHashSet<String> deliveries = new LinkedHashSet<>();
    private final HttpServer http;
    private final ExecutorService requests = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), new ThreadPoolExecutor.CallerRunsPolicy());
    private final SecretKeySpec secret;
    private final GitHubEvents events;

    // A repository always uses the same serial queue. Late events fetch fresh state.
    private final ExecutorService[] workers = IntStream.range(0, 4)
            .mapToObj(index -> new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16)))
            .toArray(ExecutorService[]::new);

    public WebhookServer(InetSocketAddress address, byte[] secret, GitHubEvents events) throws IOException {
        if (secret.length < 32) throw new IllegalArgumentException("Use at least 32 secret bytes");
        this.secret = new SecretKeySpec(secret, "HmacSHA256");
        this.events = events;
        http = HttpServer.create(address, 32);
        http.setExecutor(requests);
        http.createContext("/github", this::handle);
    }

    public void start() {
        http.start();
    }

    public int port() {
        return http.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            int status;
            try {
                status = receive(exchange);
            } catch (GeneralSecurityException failure) {
                status = 500;
            } catch (RuntimeException invalid) {
                status = 400;
            }
            exchange.sendResponseHeaders(status, -1);
        }
    }

    private int receive(HttpExchange exchange) throws IOException, GeneralSecurityException {
        if (!exchange.getRequestURI().getPath().equals("/github")) return 404;
        if (!exchange.getRequestMethod().equals("POST")) return 405;
        var headers = exchange.getRequestHeaders();
        byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) return 413;
        String signature = headers.getFirst("X-Hub-Signature-256");
        if (signature == null || !signature.matches("sha256=[0-9a-f]{64}")) return 401;
        var mac = Mac.getInstance(secret.getAlgorithm());
        mac.init(secret);
        byte[] supplied = HexFormat.of().parseHex(signature.substring("sha256=".length()));
        if (!MessageDigest.isEqual(mac.doFinal(body), supplied)) return 401;

        String event = headers.getFirst("X-GitHub-Event");
        String delivery = headers.getFirst("X-GitHub-Delivery");
        if (event == null || delivery == null || !delivery.matches("[a-zA-Z0-9-]{1,100}")) return 400;
        var payload = MAPPER.readTree(body);
        if (!payload.isObject()) return 400;
        if (!events.supports(event, payload)) return 204;
        long repositoryId = payload.at("/repository/id").asLong(0);
        if (repositoryId <= 0 || payload.at("/installation/id").asLong(0) <= 0) return 400;
        var worker = workers[Math.floorMod(repositoryId, workers.length)];
        return enqueue(worker, delivery, event, payload);
    }

    private synchronized int enqueue(ExecutorService worker, String delivery, String event, JsonNode payload) {
        if (!deliveries.add(delivery)) return 204;
        try {
            worker.execute(() -> process(delivery, event, payload));
            if (deliveries.size() > RECENT_DELIVERIES) deliveries.removeFirst();
            return 202;
        } catch (RejectedExecutionException busy) {
            deliveries.remove(delivery);
            return 503;
        }
    }

    private void process(String delivery, String event, JsonNode payload) {
        try {
            events.process(event, payload);
        } catch (Exception failure) {
            synchronized (this) {
                deliveries.remove(delivery);
            }
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            System.err.println("Delivery " + delivery + " failed (" + failure.getClass().getSimpleName() + "). Retry it.");
        }
    }

    @Override
    public void close() {
        http.stop(1);
        requests.shutdownNow();
        for (var worker : workers) worker.shutdown();
        for (var worker : workers) {
            try {
                if (!worker.awaitTermination(5, TimeUnit.SECONDS)) worker.shutdownNow();
            } catch (InterruptedException interrupted) {
                worker.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }
}
