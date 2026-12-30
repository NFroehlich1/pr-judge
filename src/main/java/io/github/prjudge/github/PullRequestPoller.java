package io.github.prjudge.github;

import io.github.prjudge.ai.DiffReview;
import io.github.prjudge.domain.ReviewPolicy;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** One pass over an operator-selected list. The host scheduler owns the interval. */
public record PullRequestPoller(long appId, List<Target> targets) {
    public record Target(long installationId, long repositoryId, String fullName, ReviewPolicy policy) {
        public Target {
            if (installationId <= 0 || repositoryId <= 0 || fullName.isBlank()) {
                throw new IllegalArgumentException("Invalid polling target");
            }
            Objects.requireNonNull(policy);
        }
    }

    public PullRequestPoller {
        targets = List.copyOf(targets);
        if (appId <= 0 || targets.isEmpty()) throw new IllegalArgumentException("Missing app or targets");
        var repositories = new HashSet<Long>();
        for (var target : targets) {
            if (!repositories.add(target.repositoryId())) throw new IllegalArgumentException("Duplicate polling target");
        }
    }

    public void poll(GitHubApi api, DiffReview review) throws InterruptedException, IOException {
        poll(api, review, null);
    }

    public void poll(GitHubApi api, DiffReview review, Path directory) throws InterruptedException, IOException {
        if (directory == null || !review.external()) {
            pollTargets(api, review, directory);
            return;
        }
        OperatorFiles.requirePrivateDirectory(directory);
        // A manual invocation can overlap the scheduler before either sees a check on GitHub.
        try (var channel = FileChannel.open(directory.resolve("poll.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock != null) pollTargets(api, review, directory);
            else System.out.println("Another poll is already running.");
        } catch (OverlappingFileLockException busy) {
            System.out.println("Another poll is already running.");
        }
    }

    private void pollTargets(GitHubApi api, DiffReview review, Path directory) throws IOException, InterruptedException {
        int failed = 0;
        for (var target : targets) {
            try {
                inspect(api, target, review, directory);
            } catch (InterruptedException stopped) {
                throw stopped;
            } catch (Exception failure) {
                failed++;
                System.err.printf("Polling repository %d failed (%s).%n",
                        target.repositoryId(), failure.getClass().getSimpleName());
            }
        }
        if (failed > 0) throw new IOException("Polling incomplete");
    }

    private void inspect(GitHubApi api, Target target, DiffReview review, Path directory) throws Exception {
        var repository = api.connect(target.installationId(), target.repositoryId(), target.fullName());
        var numbers = new ArrayList<Integer>();
        repository.pages("/pulls?state=open", pull -> numbers.add(pull.path("number").asInt()));
        var check = new PullRequestCheck(repository, target.repositoryId(), target.policy(), review);
        int published = 0;
        int errors = 0;
        if (directory != null && review.external() && target.policy().web() && target.policy().budgets().isEmpty()) {
            try {
                MergeBaseline.update(repository, directory, target, numbers);
            } catch (IOException | RuntimeException failure) {
                // Missing advisory history must not prevent fresh reviews on the new base.
                errors++;
                System.err.printf("Repository %d merge context unavailable (%s).%n",
                        target.repositoryId(), failure.getClass().getSimpleName());
            }
        }
        for (int number : numbers) {
            try {
                if (check.poll(number, appId, directory)) published++;
            } catch (IOException | RuntimeException failure) {
                errors++;
                System.err.printf("Could not check PR %d (%s).%n", number, failure.getClass().getSimpleName());
            }
        }
        System.out.printf("Repository %d, open PRs %d, checks published %d, errors %d.%n",
                target.repositoryId(), numbers.size(), published, errors);
        if (errors > 0) throw new IOException("Some PRs could not be checked");
    }
}
