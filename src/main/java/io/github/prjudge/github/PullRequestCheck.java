package io.github.prjudge.github;

import io.github.prjudge.ReviewSession;
import io.github.prjudge.ai.DiffReview;
import io.github.prjudge.ai.DiffReview.Result;
import io.github.prjudge.ai.Patch;
import io.github.prjudge.ai.ReviewContext;
import io.github.prjudge.domain.ReviewPlan;
import io.github.prjudge.domain.ReviewPolicy;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;

import static io.github.prjudge.domain.ReviewStatus.*;

final class PullRequestCheck {
    static final String NAME = "PR Judge / Merge Gate";
    private final GitHubApi.Repository repository;
    private final long repositoryId;
    private final ReviewPolicy policy;
    private final DiffReview review;

    PullRequestCheck(GitHubApi.Repository repository, long repositoryId, ReviewPolicy policy, DiffReview review) {
        this.repository = repository;
        this.repositoryId = repositoryId;
        this.policy = policy;
        this.review = review;
    }

    void run(int number) throws IOException, InterruptedException {
        evaluate(number, OptionalLong.empty(), null);
    }

    boolean poll(int number, long appId, Path directory) throws IOException, InterruptedException {
        return evaluate(number, OptionalLong.of(appId), directory);
    }

    private boolean evaluate(int number, OptionalLong pollingApp, Path directory) throws IOException, InterruptedException {
        if (number <= 0) throw new IOException("Invalid pull request number");
        String path = "/pulls/" + number;
        var pull = repository.get(path);
        if (!pull.path("state").asString("").equals("open")) return false;
        String head = pull.at("/head/sha").asString();
        String base = pull.at("/base/sha").asString();
        if (pull.at("/base/repo/id").asLong(0) != repositoryId || !head.matches("[a-f0-9]{40}")
                || !base.matches("[a-f0-9]{40}")) throw new IOException("Unexpected pull request");

        String identity = review.engine() + "/" + repositoryId + "/" + number + "/" + base;
        ReviewStore store = null;
        if (policy != null) {
            // The commit pair fixes the file list. Check the cache before downloading any source.
            var plan = new ReviewPlan(repositoryId, number, base, head, List.of(), policy);
            identity += "/" + new ReviewSession(plan).key();
            if (review.external() && directory != null) {
                store = new ReviewStore(directory, plan, review.engine());
                identity += store.evidenceKey();
            }
        }
        var target = new GitHubCheck(repository, repositoryId, number, head, base, review.engine(), identity, review.external());
        var previous = pollingApp.isPresent() ? target.previousRun(pollingApp.getAsLong()) : null;
        if (previous != null && !"completed".equals(previous.path("status").asString(""))) {
            return recover(target, previous, store, pull);
        }
        if (store != null) store.countLookup(previous != null);
        if (previous != null && (review.external() || !Result.retryable(previous.at("/output/title").asString("")))) {
            return false;
        }

        long check = previous == null ? target.start() : previous.path("id").asLong();
        var result = analyze(check, path, pull, store);
        if (previous != null && result.status() == ERROR) return false;
        target.finish(check, result);
        return true;
    }

    private boolean recover(GitHubCheck target, JsonNode running, ReviewStore store, JsonNode pull)
            throws IOException, InterruptedException {
        long check = running.path("id").asLong();
        Result result = store == null ? null : store.pending(check);
        if (result == null) {
            if (!GitHubCheck.interrupted(running)) return false;
            result = new Result(ERROR, "Interrupted review. No saved result. Retry on a new revision.");
        } else if (!isPublicPull(pull) || !current("/pulls/" + target.number(), pull, store)) {
            result = new Result(STALE, "Revision or review permissions changed before publication.");
        }
        target.finish(check, result);
        return true;
    }

    private Result analyze(long check, String path, JsonNode pull, ReviewStore store) throws InterruptedException {
        long started = System.nanoTime();
        try {
            Result blocked = store == null ? null : store.testFailure();
            var context = store == null || blocked != null ? new ReviewContext() : store.load();
            var result = blocked == null ? inspect(path, pull, context) : blocked;
            if (!current(path, pull, store)) {
                return new Result(STALE, "The revision or test evidence changed during review. Discarding the old analysis.");
            }
            if (store == null) return result;
            long durationMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            return store.record(check, context, result, durationMillis);
        } catch (IOException | RuntimeException failure) {
            return new Result(ERROR, "Unable to verify the GitHub diff or review history. Check installation and operator state.");
        }
    }

    private boolean current(String path, JsonNode pull, ReviewStore store) throws IOException, InterruptedException {
        var latest = repository.get(path);
        if (review.external() && isPublicPull(pull) && !isPublicPull(latest)) return false;
        return sameRevision(pull, latest) && (store == null || store.unchanged());
    }

    private Result inspect(String path, JsonNode pull, ReviewContext context) throws IOException, InterruptedException {
        if (policy == null) return new Result(UNVERIFIED, "Select this repository in the operator policy.");
        if (review.external() && !isPublicPull(pull)) {
            return new Result(UNVERIFIED, "External review requires public head and base repositories.");
        }
        int expected = pull.path("changed_files").asInt(-1);
        if (expected <= 0 || expected > DiffReview.MAX_FILES) return new Result(UNVERIFIED, "Provide 1–100 changed files.");
        var patches = new ArrayList<Patch>();
        repository.pages(path + "/files", file -> {
            var patch = Patch.fromGitHub(file.path("filename").asString(), file.path("patch").asString(null),
                    file.path("additions").asInt(-1), file.path("deletions").asInt(-1));
            if ("renamed".equals(file.path("status").asString(""))) {
                patch = patch.renamedFrom(file.path("previous_filename").asString(""));
            }
            patches.add(patch);
        });
        if (patches.size() != expected) return new Result(UNVERIFIED, "Incomplete GitHub file inventory.");
        if (!review.external()) return review.review(policy, patches);
        return review.review(policy, patches, () -> {
            var current = repository.get(path);
            if (!isPublicPull(current) || !sameRevision(pull, current)) {
                throw new IOException("External review no longer permitted");
            }
        }, context);
    }

    private static boolean isPublicPull(JsonNode pull) {
        for (String side : List.of("head", "base")) {
            var repo = pull.path(side).path("repo");
            var restricted = repo.path("private");
            if (!restricted.isBoolean() || restricted.asBoolean() || !"public".equals(repo.path("visibility").asString(""))) {
                return false;
            }
        }
        return true;
    }

    private boolean sameRevision(JsonNode before, JsonNode after) {
        for (String field : List.of("/head/sha", "/base/sha", "/base/ref", "/state", "/changed_files")) {
            if (!before.at(field).equals(after.at(field))) return false;
        }
        return true;
    }
}
