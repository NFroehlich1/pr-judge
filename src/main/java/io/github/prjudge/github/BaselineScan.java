package io.github.prjudge.github;

import io.github.prjudge.ReviewSession;
import io.github.prjudge.ai.DiffReview;
import io.github.prjudge.ai.OpenAiReview;
import io.github.prjudge.ai.ReviewContext;
import io.github.prjudge.domain.ReviewPolicy;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static io.github.prjudge.Json.MAPPER;
import static io.github.prjudge.domain.ReviewStatus.STALE;

/** A repository snapshot belongs to a commit, never to the mutable working tree. */
public final class BaselineScan {
    public static final int MAX_GENERATIONS = 16;
    private static final int MAX_REPORT_BYTES = 16 * 1024 * 1024;
    private static final ReviewPolicy POLICY = new ReviewPolicy(true, Map.of());
    private static final String VERSION = ReviewSession.digest(List.of("baseline-v1", OpenAiReview.PROFILE.engine(),
            POLICY.requiredRows(), new TreeMap<>(ReviewContext.categoryNames())));

    private BaselineScan() {}

    record Report(RepositoryIndex index, String engine, Map<String, String> exclusions,
                  ReviewContext.Snapshot snapshot, List<ReviewContext.Evidence> observations,
                  List<ReviewContext.Usage> usage, DiffReview.Result result) {
        Report {
            verifyInventory(index, snapshot, exclusions);
            verifyCriteria(observations);
        }

        private static void verifyInventory(RepositoryIndex index, ReviewContext.Snapshot snapshot,
                                            Map<String, String> exclusions) {
            var inventory = new HashSet<>(snapshot.hashes().keySet());
            inventory.addAll(exclusions.keySet());
            if (!inventory.equals(index.fileHashes().keySet())
                    || inventory.size() != snapshot.hashes().size() + exclusions.size()
                    || snapshot.hashes().isEmpty() || !index.commit().equals(snapshot.head())) {
                throw new IllegalArgumentException("Incomplete baseline inventory");
            }
        }

        private static void verifyCriteria(List<ReviewContext.Evidence> observations) {
            var counts = new TreeMap<String, Integer>();
            for (var row : observations) {
                if (row.method().equals(ReviewContext.FILE_CHECK) || row.method().equals(ReviewContext.REUSED_FILE_CHECK)) continue;
                counts.merge(row.criterion(), 1, Integer::sum);
            }
            // Each primary batch must answer Q01.01. An interaction pass uses parent IDs instead.
            int batches = counts.getOrDefault("Q01.01", 0);
            int interactions = batches > 1 ? 1 : 0;
            for (String id : ReviewContext.categoryNames().keySet()) {
                int expected = id.contains(".") ? batches : interactions;
                if (id.startsWith("A")) expected = batches + interactions;
                if (batches == 0 || counts.getOrDefault(id, 0) != expected) {
                    throw new IllegalArgumentException("Incomplete baseline criteria");
                }
            }
        }
    }

    private static Path reportFile(Path directory, String commit) {
        return directory.resolve("scan-" + commit + "-" + VERSION + ".json");
    }

    static Report load(Path directory, String commit) throws IOException {
        var saved = ReviewStore.read(reportFile(directory, commit), Report.class, MAX_REPORT_BYTES);
        if (saved == null) return null;
        if (!commit.equals(saved.index().commit()) || !VERSION.equals(saved.index().policyVersion())
                || !OpenAiReview.PROFILE.engine().equals(saved.engine())) {
            throw new IOException("Baseline does not match the requested revision and policy");
        }
        return saved;
    }

    public static DiffReview.Result run(Path checkout, Path directory, OpenAiReview model)
            throws IOException, InterruptedException {
        return run(checkout, directory, model, MAX_GENERATIONS);
    }

    public static DiffReview.Result run(Path checkout, Path directory, OpenAiReview model, int generationLimit)
            throws IOException, InterruptedException {
        if (generationLimit > MAX_GENERATIONS) throw new IllegalArgumentException("Baseline generation limit exceeded");
        return scan(checkout, directory, DiffReview.baseline(model, generationLimit));
    }

    static DiffReview.Result scan(Path checkout, Path directory, DiffReview reviewer)
            throws IOException, InterruptedException {
        ReviewStore.requirePrivateDirectory(directory);
        // Git would otherwise discover a parent repository and send a larger tree than requested.
        if (!Files.exists(checkout.resolve(".git"))) throw new IOException("Expected the checkout root");
        if (directory.toRealPath().startsWith(checkout.toRealPath())) {
            throw new IOException("Store scan results outside the repository");
        }
        // Keep the lock file in place. Removing it could let another process lock a different inode.
        try (var channel = FileChannel.open(directory.resolve("scan.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Repository scanner already active");
            return reviewHead(checkout, directory, reviewer);
        } catch (OverlappingFileLockException busy) {
            throw new IOException("Repository scanner already active", busy);
        }
    }

    private static DiffReview.Result reviewHead(Path checkout, Path directory, DiffReview reviewer)
            throws IOException, InterruptedException {
        String commit = RepositoryIndex.head(checkout);
        Path output = reportFile(directory, commit);
        var files = new BaselineFiles();
        var index = RepositoryIndex.inspect(checkout, commit, VERSION, files);
        var saved = load(directory, commit);
        if (saved != null) {
            if (!index.equals(saved.index())) throw new IOException("Baseline index mismatch");
            if (!current(checkout, commit)) return stale();
            System.out.println("Reusing baseline " + commit + " · no model calls");
            return saved.result();
        }
        System.out.printf("Baseline %s · %d text files · %d excluded%n",
                commit, files.patches().size(), files.exclusions().size());

        var context = new ReviewContext(null, "", Map.of(), null, index.dependencies());
        var result = reviewer.review(POLICY, files.patches(), () -> {
            if (!current(checkout, commit)) throw new IOException("HEAD changed during scan");
        }, context);
        if (!current(checkout, commit)) return stale();
        var snapshot = context.snapshot(commit);
        if (snapshot == null || context.incompleteResponse()) return result;
        var report = new Report(index, reviewer.engine(), files.exclusions(), snapshot,
                context.observations(), context.usage(), result);
        byte[] encoded = MAPPER.writeValueAsBytes(report);
        if (encoded.length > MAX_REPORT_BYTES) throw new IOException("Baseline report too large");
        if (!current(checkout, commit)) return stale();
        ReviewStore.write(output, encoded);
        System.out.println("Stored " + output.getFileName());
        return result;
    }

    private static boolean current(Path checkout, String commit) throws IOException, InterruptedException {
        return commit.equals(RepositoryIndex.head(checkout));
    }

    private static DiffReview.Result stale() {
        return new DiffReview.Result(STALE, "HEAD changed during the scan. No baseline was published.");
    }
}
