package io.github.prjudge.github;

import io.github.prjudge.ai.DiffReview;
import io.github.prjudge.domain.ReviewPolicy;
import tools.jackson.databind.JsonNode;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;

public final class GitHubEvents {
    private static final Set<String> PR_ACTIONS = Set.of("opened", "reopened", "synchronize", "edited",
            "ready_for_review", "converted_to_draft");
    private final DiffReview review;
    private final GitHubApi api;
    private final Map<String, ReviewPolicy> policies;

    public GitHubEvents(GitHubApi api, Map<String, ReviewPolicy> policies, DiffReview review) {
        this.review = review;
        this.api = api;
        this.policies = Map.copyOf(policies);
    }

    public boolean supports(String event, JsonNode payload) {
        String action = payload.path("action").asString("");
        return switch (event) {
            case "pull_request" -> PR_ACTIONS.contains(action);
            case "push" -> payload.path("ref").asString("").startsWith("refs/heads/");
            case "check_run" -> action.equals("rerequested") &&
                    PullRequestCheck.NAME.equals(payload.at("/check_run/name").asString(""));
            default -> false;
        };
    }

    // Retain only the authenticated routing fields. Fetch PR content and policy when processing.
    record Job(String delivery, String event, long installation, long repository, String name, int number, String ref) {
        Job {
            if (!delivery.matches("[a-zA-Z0-9-]{1,100}") || installation <= 0 || repository <= 0 ||
                    name.isBlank() || name.length() > 256 || ref.length() > 1024) {
                throw new IllegalArgumentException("Invalid delivery");
            }
            boolean valid = switch (event) {
                case "pull_request" -> number > 0;
                case "push" -> ref.startsWith("refs/heads/") && ref.length() > "refs/heads/".length();
                case "check_run" -> ref.matches("[0-9a-f]{40}");
                default -> false;
            };
            if (!valid) throw new IllegalArgumentException("Invalid delivery target");
        }

        static Job from(String delivery, String event, JsonNode payload) {
            String ref = switch (event) {
                case "push" -> payload.path("ref").asString("");
                case "check_run" -> payload.at("/check_run/head_sha").asString("");
                default -> "";
            };
            return new Job(delivery, event, payload.at("/installation/id").asLong(0),
                    payload.at("/repository/id").asLong(0), payload.at("/repository/full_name").asString(""),
                    payload.at("/pull_request/number").asInt(0), ref);
        }
    }

    void process(Job job) throws Exception {
        long id = job.repository();
        var repository = api.connect(job.installation(), id, job.name());
        var check = new PullRequestCheck(repository, id, policies.get(Long.toString(id)), review);
        var numbers = new ArrayList<Integer>();
        switch (job.event()) {
            case "push" -> {
                String branch = job.ref().substring("refs/heads/".length());
                String filter = URLEncoder.encode(branch, StandardCharsets.UTF_8);
                repository.pages("/pulls?state=open&base=" + filter, pr -> numbers.add(pr.path("number").asInt()));
            }
            case "check_run" -> {
                String sha = job.ref();
                repository.pages("/pulls?state=open", pr -> {
                    if (sha.equals(pr.at("/head/sha").asString())) numbers.add(pr.path("number").asInt());
                });
            }
            case "pull_request" -> numbers.add(job.number());
            default -> throw new IllegalArgumentException("Unsupported event");
        }
        for (int number : numbers) {
            if (number <= 0) throw new IllegalArgumentException("Invalid pull request");
            check.run(number);
        }
    }
}
