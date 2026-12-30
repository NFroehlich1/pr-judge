package io.github.prjudge.github;

import io.github.prjudge.ai.DiffReview.Result;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/** One publication target. Only a matching app, revision and policy can resume it. */
record GitHubCheck(GitHubApi.Repository repository, long repositoryId, int number, String head, String base,
                   String engine, String identity, boolean external) {
    private static final Duration MAX_ATTEMPT_AGE = Duration.ofHours(2);

    static boolean interrupted(JsonNode check) {
        String start = check.path("started_at").asString(check.path("created_at").asString(""));
        if (start.isBlank()) return true;
        return Instant.parse(start).plus(MAX_ATTEMPT_AGE).isBefore(Instant.now());
    }

    long start() throws IOException, InterruptedException {
        var started = repository.write("POST", "/check-runs", Map.of(
                "name", PullRequestCheck.NAME, "head_sha", head, "status", "in_progress", "external_id", identity));
        long checkId = started.path("id").asLong(0);
        if (checkId <= 0) throw new IOException("Missing check run ID");
        return checkId;
    }

    JsonNode previousRun(long appId) throws IOException, InterruptedException {
        String query = "?filter=latest&app_id=" + appId + "&check_name=" + URLEncoder.encode(PullRequestCheck.NAME, StandardCharsets.UTF_8);
        var runs = repository.get("/commits/" + head + "/check-runs" + query).path("check_runs");
        if (!runs.isArray()) throw new IOException("Unexpected check list");
        for (var run : runs) {
            if (run.at("/app/id").asLong(0) != appId || !PullRequestCheck.NAME.equals(run.path("name").asString(""))) continue;
            boolean completed = "completed".equals(run.path("status").asString(""));
            if (head.equals(run.path("head_sha").asString("")) && identity.equals(run.path("external_id").asString(""))
                    && (completed || external) && run.path("id").asLong(0) > 0) return run;
        }
        return null;
    }

    void finish(long check, Result result)
            throws IOException, InterruptedException {
        String revision = "PR #" + number + " · head " + head + " · base " + base + "\n\n"
                + "Reviewer · " + engine + "\n\n";
        String conclusion = result.status().allowsMerge() ? "success" : "failure";
        var output = Map.of("title", result.title(), "summary", revision + result.summary());
        repository.write("PATCH", "/check-runs/" + check, Map.of(
                "status", "completed", "conclusion", conclusion, "output", output));
        System.out.printf("Repository %d PR %d check %d %s%n", repositoryId, number, check, result.status());
    }
}
