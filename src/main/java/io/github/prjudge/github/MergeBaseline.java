package io.github.prjudge.github;

import io.github.prjudge.ai.DiffReview;
import io.github.prjudge.ai.ReviewContext.Snapshot;
import io.github.prjudge.domain.ReviewPlan;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static io.github.prjudge.Json.MAPPER;

/** Advisory context only. A merge never promotes a PR verdict to a repository scan. */
record MergeBaseline(String engine, long repository, int pull, String base, String head, Snapshot context) {
    private record OpenPulls(Set<Integer> numbers) {}

    private static Path file(Path directory, long repository, String commit) {
        return directory.resolve("merged-" + repository + "-" + commit + ".json");
    }

    static Snapshot load(Path directory, long repository, String commit) throws IOException {
        var saved = OperatorFiles.read(file(directory, repository, commit), MergeBaseline.class);
        if (saved == null || !DiffReview.EXTERNAL_ENGINE.equals(saved.engine())) return null;
        if (saved.repository() != repository || !commit.equals(saved.context().head())) {
            throw new IOException("Unexpected merge context");
        }
        return saved.context();
    }

    static void update(GitHubApi.Repository api, Path directory, PullRequestPoller.Target target,
                       List<Integer> open) throws IOException, InterruptedException {
        OperatorFiles.requirePrivateDirectory(directory);
        var tracking = directory.resolve("open-" + target.repositoryId() + ".json");
        var before = OperatorFiles.read(tracking, OpenPulls.class);
        var now = new OpenPulls(Set.copyOf(open));
        if (now.equals(before)) return;
        if (before != null) {
            for (int number : before.numbers()) {
                if (!now.numbers().contains(number)) checkMerge(api, directory, target, number);
            }
        }
        OperatorFiles.write(tracking, MAPPER.writeValueAsBytes(now));
    }

    private static void checkMerge(GitHubApi.Repository api, Path directory, PullRequestPoller.Target target,
                                   int number) throws IOException, InterruptedException {
        var pull = api.get("/pulls/" + number);
        var mergedFlag = pull.path("merged");
        if (!"closed".equals(pull.path("state").asString("")) || !mergedFlag.isBoolean() || !mergedFlag.asBoolean()
                || pull.at("/base/repo/id").asLong(0) != target.repositoryId()
                || !"public".equals(pull.at("/base/repo/visibility").asString(""))) return;
        String merge = pull.path("merge_commit_sha").asString("");
        if (!merge.matches("[0-9a-f]{40}")) return;
        var plan = new ReviewPlan(target.repositoryId(), number, pull.at("/base/sha").asString(""),
                pull.at("/head/sha").asString(""), List.of(), target.policy());
        var store = new ReviewStore(directory, plan, DiffReview.EXTERNAL_ENGINE);
        var context = store.mergedContext(merge);
        if (context == null) return;
        var merged = new MergeBaseline(DiffReview.EXTERNAL_ENGINE, plan.repositoryId(), number,
                plan.base(), plan.head(), context);
        var bytes = MAPPER.writeValueAsBytes(merged);
        if (bytes.length > OperatorFiles.MAX_BYTES) return;
        OperatorFiles.write(file(directory, plan.repositoryId(), merge), bytes);
    }
}
