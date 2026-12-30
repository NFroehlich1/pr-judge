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
import java.util.List;
import java.util.Map;

/** One publication target. Only a matching app, revision and policy can resume it. */
record GitHubCheck(GitHubApi.Repository repository, long repositoryId, int number, String head, String base,
                   String engine, String identity, Retry retry) {
    private static final Duration MAX_ATTEMPT_AGE = Duration.ofHours(2);

    private static final List<Duration> LOOKUP_DELAYS = List.of(Duration.ofMillis(250), Duration.ofSeconds(1));

    static final class Unconfirmed extends IOException {
        Unconfirmed(long check) {
            super("Could not confirm GitHub check " + check + " after publication lookups.");
        }
    }

    @FunctionalInterface
    interface Freshness {
        boolean current() throws IOException, InterruptedException;
    }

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

    private enum Publication { WRITE, SKIP, WAIT }

    // A check we just started can be absent from the list. Retry the lookup, never the analysis.
    boolean active(Run run) throws IOException, InterruptedException {
        for (int lookup = 0; ; lookup++) {
            var action = publication(run.attempt(), latest(run.appId()));
            if (action != Publication.WAIT) return action == Publication.WRITE;
            if (lookup == LOOKUP_DELAYS.size()) throw new Unconfirmed(run.attempt().id());
            Thread.sleep(LOOKUP_DELAYS.get(lookup));
        }
    }

    private Publication publication(Attempt expected, JsonNode latest) {
        if (latest == null) return Publication.WAIT;
        String key = latest.path("external_id").asString("");
        long id = latest.path("id").asLong();
        if (key.isBlank() || id < expected.id()) return Publication.WAIT;
        var active = new Attempt(key, id);
        if (expected.resolve(active, "EXECUTING", null) == ReviewStatus.STALE) {
            return id == expected.id() ? Publication.WAIT : Publication.SKIP;
        }
        String status = latest.path("status").asString("");
        if (status.equals("in_progress")) return Publication.WRITE;
        if (!status.equals("completed")) return Publication.WAIT;
        boolean localRetry = retry == Retry.TRANSIENT_FAILURES
                && "failure".equals(latest.path("conclusion").asString(""))
                && Result.retryable(latest.at("/output/title").asString(""));
        return localRetry ? Publication.WRITE : Publication.SKIP;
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

    boolean finish(Run run, Result result, Freshness freshness)
            throws IOException, InterruptedException {
        if (!active(run)) return false;
        if (result.status().allowsMerge() && !freshness.current()) {
            result = new Result(ReviewStatus.STALE, "Revision or evidence changed before publication.");
        }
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
