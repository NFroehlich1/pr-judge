package io.github.prjudge.github;

import io.github.prjudge.ReviewSession;
import io.github.prjudge.ai.DiffReview;
import io.github.prjudge.ai.DiffReview.Note;
import io.github.prjudge.ai.DiffReview.Result;
import io.github.prjudge.ai.ReviewContext;
import io.github.prjudge.ai.ReviewContext.Snapshot;
import io.github.prjudge.domain.ReviewPlan;
import io.github.prjudge.domain.ReviewStatus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import static io.github.prjudge.Json.MAPPER;
import static java.nio.file.StandardCopyOption.*;

/** Operator-owned state only. No checkout paths or model-controlled file names. */
final class ReviewStore {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_ARCHIVE_BYTES = 16 * MAX_BYTES;
    private final Path cache;
    private final Path receipt;
    private final Path journal;
    private final Path counters;
    private final String engine;
    private final Path directory;
    private final Path history;
    private final Path evidence;
    private final ReviewPlan plan;
    private final String scope;
    private final Tests tests;
    private final Snapshot baseline;

    record History(String scope, Snapshot snapshot) {
        History {
            Objects.requireNonNull(scope);
            Objects.requireNonNull(snapshot);
        }
    }

    record Tests(String head, String base, int passed, int failed, int skipped) {
        Tests {
            if (!head.matches("[a-f0-9]{40}") || !base.matches("[a-f0-9]{40}") ||
                    passed < 0 || failed < 0 || skipped < 0) throw new IllegalArgumentException("Invalid test results");
        }

        String summary() {
            return "Operator test results · " + passed + " passed · " + failed + " failed · " + skipped + " skipped";
        }
    }

    ReviewStore(Path directory, ReviewPlan plan, String engine) throws IOException {
        requirePrivateDirectory(directory);
        this.directory = directory;
        this.plan = plan;
        this.engine = engine;
        String key = plan.repositoryId() + "-" + plan.number();
        cache = directory.resolve("batches-" + key + ".json");
        receipt = directory.resolve("publication-" + key + ".json");
        journal = directory.resolve("evidence-" + key + ".json");
        counters = directory.resolve("lookups-" + key + ".json");
        history = directory.resolve("review-" + key + ".json");
        evidence = directory.resolve("tests-" + key + ".json");
        baseline = currentBaseline();
        scope = ReviewSession.digest(List.of(engine, plan.repositoryId(), plan.number(), plan.base(),
                plan.policy().web(), new TreeMap<>(plan.policy().budgets())));
        tests = currentTests();
    }

    static void requirePrivateDirectory(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) ||
                !Files.getPosixFilePermissions(directory).equals(PosixFilePermissions.fromString("rwx------"))) {
            throw new IOException("Use a private operator directory");
        }
    }

    private Snapshot currentBaseline() throws IOException {
        if (!DiffReview.EXTERNAL_ENGINE.equals(engine)
                || !plan.policy().web() || !plan.policy().budgets().isEmpty()) return null;
        var report = BaselineScan.load(directory, plan.base());
        return report == null ? null : report.snapshot();
    }

    private Tests currentTests() throws IOException {
        Tests result = read(evidence, Tests.class);
        if (result == null || !plan.head().equals(result.head()) || !plan.base().equals(result.base())) return null;
        return result;
    }

    String evidenceKey() {
        if (baseline == null && tests == null) return "";
        if (baseline == null) return "/" + ReviewSession.digest(tests);
        return "/" + ReviewSession.digest(List.of(baseline.head(), baseline.open(), tests == null ? "" : tests));
    }

    boolean unchanged() throws IOException {
        return Objects.equals(tests, currentTests()) && Objects.equals(baseline, currentBaseline());
    }

    Result testFailure() {
        String reason = blockingTests();
        if (reason.isEmpty()) return null;
        var status = tests.failed() > 0 ? ReviewStatus.FAILED : ReviewStatus.UNVERIFIED;
        return new Result(status, reason + ". A complete passing run is required.");
    }

    String blockingTests() {
        if (tests == null || (tests.passed() > 0 && tests.failed() == 0 && tests.skipped() == 0)) return "";
        return tests.summary();
    }

    // New background invalidates cached answers but must never erase unresolved PR findings.
    private String batchScope() {
        return scope + evidenceKey();
    }

    private record Batches(String scope, String head, Map<String, Map<String, Note>> rows) {}

    ReviewContext load() throws IOException {
        var prior = previous();
        Map<String, Map<String, Note>> batches = Map.of();
        if (prior != null && tests == null) {
            var saved = read(cache, Batches.class);
            if (saved != null && batchScope().equals(saved.scope()) && prior.head().equals(saved.head())) {
                batches = saved.rows();
            }
        }
        return new ReviewContext(prior, tests == null ? "" : tests.summary(), batches, baseline);
    }

    Snapshot previous() throws IOException {
        var last = read(history, History.class);
        return last != null && scope.equals(last.scope()) ? last.snapshot() : null;
    }

    String policyVersion() {
        return ReviewSession.digest(List.of(plan.policy().web(), new TreeMap<>(plan.policy().budgets())));
    }

    record Lookups(long hits, long misses) {
        Lookups {
            if (hits < 0 || misses < 0) throw new IllegalArgumentException("Invalid counters");
        }
    }

    Lookups lookups() throws IOException {
        var values = read(counters, Lookups.class);
        return values == null ? new Lookups(0, 0) : values;
    }

    void countLookup(boolean hit) {
        try {
            recordLookup(hit);
        } catch (IOException | RuntimeException unavailable) {
            System.err.println("Review lookup metrics unavailable.");
        }
    }

    private void recordLookup(boolean hit) throws IOException {
        var values = lookups();
        var next = hit ? new Lookups(values.hits() + 1, values.misses())
                : new Lookups(values.hits(), values.misses() + 1);
        write(counters, MAPPER.writeValueAsBytes(next));
    }

    EvidenceLog archive() throws IOException {
        var value = read(journal, EvidenceLog.class, MAX_ARCHIVE_BYTES);
        return value == null ? new EvidenceLog(List.of()) : value;
    }

    boolean matches(EvidenceLog.Run run) {
        return scope.equals(run.scope()) && run.head().equals(plan.head()) && run.base().equals(plan.base())
                && run.policyVersion().equals(policyVersion()) && evidenceKey().equals(run.testKey());
    }

    EvidenceLog.Run importSnapshot() throws IOException {
        var prior = previous();
        if (prior == null || !prior.head().equals(plan.head())) throw new IOException("No matching snapshot");
        var findings = prior.open().stream().map(issue -> new EvidenceLog.Finding(issue,
                EvidenceLog.State.OPEN, "Imported snapshot. Earlier transitions unknown.")).toList();
        var rows = prior.open().stream().map(issue -> new ReviewContext.Evidence(issue.category(),
                issue.path(), "Prior AI finding", issue.note())).toList();
        return new EvidenceLog.Run(0, scope, plan.base(), plan.head(), policyVersion(), engine, "", tests,
                "", ReviewStatus.UNVERIFIED, null, List.of(), prior.hashes(), rows, findings, false);
    }

    EvidenceLog.Run run(long checkId, ReviewContext context, ReviewStatus status, long durationMillis) throws IOException {
        var snapshot = context.snapshot(plan.head());
        var hashes = snapshot == null ? Map.<String, String>of() : snapshot.hashes();
        var findings = archive().changes(scope, context.alignedPrevious(), snapshot, context.resolutions());
        return new EvidenceLog.Run(checkId, scope, plan.base(), plan.head(), policyVersion(), engine, evidenceKey(),
                tests, Instant.now().toString(), status, durationMillis,
                context.usage(), hashes, context.observations(), findings, snapshot != null);
    }

    void publish(EvidenceLog.Run run) throws IOException {
        var retained = archive().append(run).runs();
        var data = MAPPER.writeValueAsBytes(new EvidenceLog(retained));
        while (data.length > MAX_ARCHIVE_BYTES && retained.size() > 1) {
            retained = retained.subList(1, retained.size());
            data = MAPPER.writeValueAsBytes(new EvidenceLog(retained));
        }
        if (data.length > MAX_ARCHIVE_BYTES) throw new IOException("Evidence archive too large");
        write(journal, data);
    }

    // A receipt is only for replaying the same GitHub write after a transport failure.
    private record Receipt(long checkId, String scope, String head, String testKey, Result result) {}

    Result pending(long checkId) throws IOException {
        var saved = read(receipt, Receipt.class);
        if (saved == null || saved.checkId() != checkId || !scope.equals(saved.scope())
                || !plan.head().equals(saved.head()) || !evidenceKey().equals(saved.testKey())) return null;
        return saved.result();
    }

    Result record(long checkId, ReviewContext context, Result result, long durationMillis) throws IOException {
        var run = run(checkId, context, result.status(), durationMillis);
        var output = new Result(result.status(), run.summary() + "\n\n" + result.summary());
        publish(run);
        if (result.status() != ReviewStatus.ERROR) save(context);
        var saved = new Receipt(checkId, scope, plan.head(), evidenceKey(), output);
        write(receipt, MAPPER.writeValueAsBytes(saved));
        return output;
    }

    static <T> T read(Path file, Class<T> type) throws IOException {
        return read(file, type, MAX_BYTES);
    }

    static <T> T read(Path file, Class<T> type, int limit) throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > limit) {
            throw new IOException("Invalid operator state");
        }
        var data = MAPPER.readValue(Files.readAllBytes(file), type);
        if (data == null) throw new IOException("Missing operator state");
        return data;
    }

    void save(ReviewContext context) throws IOException {
        var snapshot = context.snapshot(plan.head());
        if (snapshot == null) return;
        byte[] data = MAPPER.writeValueAsBytes(new History(scope, snapshot));
        if (data.length > MAX_BYTES) throw new IOException("Review state too large");
        var cached = MAPPER.writeValueAsBytes(new Batches(batchScope(), plan.head(), context.reusableBatches()));
        if (cached.length > MAX_BYTES) throw new IOException("Batch evidence too large");
        write(cache, cached);
        write(history, data);
    }

    static void write(Path file, byte[] data) throws IOException {
        var temp = Files.createTempFile(file.getParent(), "review-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            Files.write(temp, data);
            Files.move(temp, file, ATOMIC_MOVE, REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
