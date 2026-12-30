package io.github.prjudge;

import io.github.prjudge.ai.DiffReview;
import io.github.prjudge.ai.Ollama;
import io.github.prjudge.ai.OpenAiReview;
import io.github.prjudge.domain.ReviewPlan;
import io.github.prjudge.domain.ReviewPolicy;
import io.github.prjudge.domain.ReviewStatus;
import io.github.prjudge.github.AppCredentials;
import io.github.prjudge.github.BaselineScan;
import io.github.prjudge.github.GitHubApi;
import io.github.prjudge.github.EvidenceReport;
import io.github.prjudge.github.GitHubEvents;
import io.github.prjudge.github.PullRequestPoller;
import io.github.prjudge.github.WebhookServer;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static io.github.prjudge.Json.MAPPER;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        try {
            if (args.length == 2 && args[0].equals("poll")) {
                var config = MAPPER.readValue(read(Path.of(args[1])), ObjectNode.class);
                var model = pollingModel(config.remove("openAiKeyFile"));
                var poller = MAPPER.treeToValue(config, PullRequestPoller.class);
                var directory = Path.of(args[1]).toAbsolutePath().getParent();
                poller.poll(github(), new DiffReview(model), directory);
                return;
            }
            if (args.length == 2 && args[0].equals("serve")) {
                serve(Path.of(args[1]), github());
                return;
            }
            System.exit(local(args));
        } catch (Exception invalid) {
            System.err.println("ERROR: check input schema, file paths and configuration (" +
                    invalid.getClass().getSimpleName() + ").");
            System.exit(ReviewStatus.ERROR.exitCode());
        }
    }

    static DiffReview.Provider pollingModel(JsonNode keyFile) throws IOException {
        if (keyFile == null) return new Ollama();
        if (!keyFile.isString() || keyFile.asString().isBlank()) {
            throw new IllegalArgumentException("Expected openAiKeyFile");
        }
        return OpenAiReview.fromKeyFile(Path.of(keyFile.asString()));
    }

    static int local(String[] args) throws Exception {
        if (args.length == 4 && args[0].equals("baseline") && args[3].equals("--openai")) {
            String limit = System.getenv("PR_JUDGE_BASELINE_MAX_GENERATIONS");
            int generations = limit == null ? BaselineScan.MAX_GENERATIONS : Integer.parseInt(limit);
            var result = BaselineScan.run(Path.of(args[1]), Path.of(args[2]), openAi(), generations);
            return printReview(result);
        }
        if (args.length >= 1 && args[0].equals("review")) {
            return review(Set.of(args));
        }
        if (args.length == 4 && args[0].equals("evidence")) {
            var reviewPlan = MAPPER.readValue(read(Path.of(args[1])), ReviewPlan.class);
            System.out.println(EvidenceReport.export(reviewPlan, Path.of(args[2]), Path.of(args[3])));
            return 0;
        }
        boolean plan = args.length == 2 && args[0].equals("plan");
        boolean evaluate = args.length == 3 && args[0].equals("evaluate");
        if (!plan && !evaluate) {
            System.err.println("Usage: baseline CHECKOUT DIRECTORY --openai | review [--web] [--openai] | plan PLAN | evaluate PLAN REPORT | evidence PLAN CHECKOUT STORE | serve POLICY | poll TARGETS");
            return ReviewStatus.ERROR.exitCode();
        }
        var session = new ReviewSession(MAPPER.readValue(read(Path.of(args[1])), ReviewPlan.class));
        if (plan) {
            System.out.println(session.template());
            return 0;
        }
        var result = session.evaluate(read(Path.of(args[2])));
        System.out.println(MAPPER.writeValueAsString(result));
        return result.status().exitCode();
    }

    private static int review(Set<String> arguments) throws Exception {
        if (!Set.of("review", "--web", "--openai").containsAll(arguments)) {
            throw new IllegalArgumentException("Use review [--web] [--openai]");
        }
        DiffReview.Provider model = arguments.contains("--openai") ? openAi() : new Ollama();
        var policy = new ReviewPolicy(arguments.contains("--web"), Map.of());
        var feedback = new DiffReview(model).reviewGitDiff(policy, System.in);
        return printReview(feedback);
    }

    private static OpenAiReview openAi() throws IOException {
        String file = System.getenv("OPENAI_API_KEY_FILE");
        String key = System.getenv("OPENAI_API_KEY");
        if ((file == null || file.isBlank()) && (key == null || key.isBlank())) {
            System.err.println("Set OPENAI_API_KEY_FILE or OPENAI_API_KEY. No request was sent.");
            throw new IOException("Missing credentials");
        }
        System.out.println("OpenAI · " + OpenAiReview.MODEL);
        if (file != null && !file.isBlank()) return OpenAiReview.fromKeyFile(Path.of(file));
        return new OpenAiReview(key);
    }

    private static int printReview(DiffReview.Result feedback) {
        System.out.println(feedback.title());
        System.out.println(feedback.summary());
        return feedback.status().exitCode();
    }

    private static GitHubApi github() throws Exception {
        var credentials = new AppCredentials(required("GITHUB_APP_CLIENT_ID"), Path.of(required("GITHUB_APP_KEY_FILE")));
        return new GitHubApi(URI.create("https://api.github.com"), credentials);
    }

    private static void serve(Path policy, GitHubApi api) throws Exception {
        var rules = MAPPER.readValue(read(policy), new TypeReference<Map<String, ReviewPolicy>>() {});
        byte[] secret = read(Path.of(required("GITHUB_WEBHOOK_SECRET_FILE"))).strip().getBytes(StandardCharsets.UTF_8);
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        var events = new GitHubEvents(api, rules, new DiffReview(new Ollama()));
        var server = new WebhookServer(new InetSocketAddress("127.0.0.1", port), secret, events,
                policy.toAbsolutePath().getParent());
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        server.start();
        System.out.println("PR Judge listening on 127.0.0.1:" + server.port() + "/github");
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name);
        return value;
    }

    private static String read(Path path) throws Exception {
        if (Files.size(path) > 2 * 1024 * 1024) throw new IllegalArgumentException("File too large");
        return Files.readString(path);
    }
}
