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

    public void process(String event, JsonNode payload) throws Exception {
        long id = payload.at("/repository/id").asLong(0);
        var repository = api.connect(payload.at("/installation/id").asLong(0), id,
                payload.at("/repository/full_name").asString(""));
        var check = new PullRequestCheck(repository, id, policies.get(Long.toString(id)), review);
        var numbers = new ArrayList<Integer>();
        switch (event) {
            case "push" -> {
                String branch = payload.path("ref").asString().substring("refs/heads/".length());
                String filter = URLEncoder.encode(branch, StandardCharsets.UTF_8);
                repository.pages("/pulls?state=open&base=" + filter, pr -> numbers.add(pr.path("number").asInt()));
            }
            case "check_run" -> {
                String sha = payload.at("/check_run/head_sha").asString();
                repository.pages("/pulls?state=open", pr -> {
                    if (sha.equals(pr.at("/head/sha").asString())) numbers.add(pr.path("number").asInt());
                });
            }
            case "pull_request" -> numbers.add(payload.at("/pull_request/number").asInt(0));
            default -> throw new IllegalArgumentException("Unsupported event");
        }
        for (int number : numbers) {
            if (number <= 0) throw new IllegalArgumentException("Invalid pull request");
            check.run(number);
        }
    }
}
