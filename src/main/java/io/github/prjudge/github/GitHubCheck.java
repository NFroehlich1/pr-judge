package io.github.prjudge.github;

import io.github.prjudge.ai.DiffReview.Result;
import io.github.prjudge.ai.ProviderProfile.Retry;
import io.github.prjudge.domain.ReviewStatus;
import io.github.prjudge.domain.ReviewStatus.Attempt;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/** One publication target. Only a matching app, revision and policy can resume it. */
record GitHubCheck(GitHubApi.Repository repository, long repositoryId, int number, String head, String base,
                   String engine, String identity, Retry retry) {
    private static final Duration MAX_ATTEMPT_AGE = Duration.ofHours(2);

    static boolean interrupted(JsonNode check) {
        String start = check.path("started_at").asString(check.path("created_at").asString(""));
        if (start.isBlank()) return true;
        return Instant.parse(start).plus(MAX_ATTEMPT_AGE).isBefore(Instant.now());
    }

    record Run(long appId, Attempt attempt) {}

    Run start() throws IOException, InterruptedException {
        var started = repository.write("POST", "/check-runs", Map.of(
                "name", PullRequestCheck.NAME, "head_sha", head, "status", "in_progress", "external_id", identity));
        long checkId = started.path("id").asLong(0);
        long appId = started.at("/app/id").asLong(0);
        if (checkId <= 0 || appId <= 0) throw new IOException("Missing check or publisher ID");
        return new Run(appId, new Attempt(identity, checkId));
    }

    JsonNode previousRun(long appId) throws IOException, InterruptedException {
        var latest = latest(appId);
        if (latest == null || !identity.equals(latest.path("external_id").asString(""))) return null;
        if ("completed".equals(latest.path("status").asString("")) || retry == Retry.PUBLICATION_ONLY) return latest;
        return null;
    }

    boolean active(Run run) throws IOException, InterruptedException {
        var latest = latest(run.appId());
        if (latest == null) return false;
        String status = latest.path("status").asString("");
        boolean localRetry = retry == Retry.TRANSIENT_FAILURES && status.equals("completed")
                && "failure".equals(latest.path("conclusion").asString(""))
                && Result.retryable(latest.at("/output/title").asString(""));
        if (!status.equals("in_progress") && !localRetry) return false;
        String key = latest.path("external_id").asString("");
        if (key.isBlank()) return false;
        var active = new Attempt(key, latest.path("id").asLong());
        return run.attempt().resolve(active, "EXECUTING", null) == ReviewStatus.RUNNING;
    }

    private JsonNode latest(long appId) throws IOException, InterruptedException {
        String query = "?filter=latest&app_id=" + appId + "&check_name=" + URLEncoder.encode(PullRequestCheck.NAME, StandardCharsets.UTF_8);
        var runs = repository.get("/commits/" + head + "/check-runs" + query).path("check_runs");
        if (!runs.isArray()) throw new IOException("Unexpected check list");
        for (var run : runs) {
            if (run.at("/app/id").asLong(0) != appId || !PullRequestCheck.NAME.equals(run.path("name").asString(""))) continue;
            if (head.equals(run.path("head_sha").asString("")) && run.path("id").asLong(0) > 0) return run;
        }
        return null;
    }

    boolean finish(Run run, Result result)
            throws IOException, InterruptedException {
        if (!active(run)) return false;
        long check = run.attempt().id();
        String revision = "PR #" + number + " · head " + head + " · base " + base + "\n\n"
                + "Reviewer · " + engine + "\n\n";
        String conclusion = result.status().allowsMerge() ? "success" : "failure";
        var output = Map.of("title", result.title(), "summary", revision + result.summary());
        repository.write("PATCH", "/check-runs/" + check, Map.of(
                "status", "completed", "conclusion", conclusion, "output", output));
        System.out.printf("Repository %d PR %d check %d %s%n", repositoryId, number, check, result.status());
        return true;
    }
}
