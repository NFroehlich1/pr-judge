package io.github.prjudge.github;

import io.github.prjudge.ReviewSession;
import io.github.prjudge.ai.OpenAiReview;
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
    private static final int MAX_STATE_BYTES = MAX_ARCHIVE_BYTES + 3 * MAX_BYTES;
    private final Path stateFile;
    private State loaded;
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
    private final BaselineScan.Report baseline;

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
        stateFile = directory.resolve("state-" + key + ".json");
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

    private BaselineScan.Report currentBaseline() throws IOException {
        if (!OpenAiReview.PROFILE.engine().equals(engine)
                || !plan.policy().web() || !plan.policy().budgets().isEmpty()) return null;
        return BaselineScan.load(directory, plan.base());
    }

    private Tests currentTests() throws IOException {
        Tests result = read(evidence, Tests.class);
        if (result == null || !plan.head().equals(result.head()) || !plan.base().equals(result.base())) return null;
        return result;
    }

    String evidenceKey() {
        if (baseline == null && tests == null) return "";
        if (baseline == null) return "/" + ReviewSession.digest(tests);
        return "/" + ReviewSession.digest(List.of(baseline.index().dependencyHash(), baseline.snapshot().head(),
                baseline.snapshot().open(), tests == null ? "" : tests));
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
            var saved = state().batches();
            if (saved != null && batchScope().equals(saved.scope()) && prior.head().equals(saved.head())) {
                batches = saved.rows();
            }
        }
        String totals = tests == null ? "" : tests.summary();
        if (baseline == null) return new ReviewContext(prior, totals, batches);
        return new ReviewContext(prior, totals, batches, baseline.snapshot(), baseline.index().dependencies());
    }

    Snapshot previous() throws IOException {
        var last = state().history();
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

    private record State(EvidenceLog archive, History history, Batches batches, Receipt receipt) {
        State {
            Objects.requireNonNull(archive);
        }
    }

    private State state() throws IOException {
        if (loaded != null) return loaded;
        loaded = read(stateFile, State.class, MAX_STATE_BYTES);
        if (loaded == null) {
            // Previous releases wrote separate files. Read them until the first atomic commit.
            var log = read(journal, EvidenceLog.class, MAX_ARCHIVE_BYTES);
            loaded = new State(log == null ? new EvidenceLog(List.of()) : log,
                    read(history, History.class), read(cache, Batches.class), read(receipt, Receipt.class));
        }
        return loaded;
    }

    EvidenceLog archive() throws IOException {
        return state().archive();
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
                context.usage(), hashes, context.observations(), findings, snapshot != null && !context.incompleteResponse());
    }

    private EvidenceLog append(EvidenceLog.Run run) throws IOException {
        var retained = archive().append(run).runs();
        var data = MAPPER.writeValueAsBytes(new EvidenceLog(retained));
        while (data.length > MAX_ARCHIVE_BYTES && retained.size() > 1) {
            retained = retained.subList(1, retained.size());
            data = MAPPER.writeValueAsBytes(new EvidenceLog(retained));
        }
        if (data.length > MAX_ARCHIVE_BYTES) throw new IOException("Evidence archive too large");
        return new EvidenceLog(retained);
    }

    // A receipt is only for replaying the same GitHub write after a transport failure.
    private record Receipt(long checkId, String scope, String head, String testKey, Result result) {}

    Result pending(long checkId) throws IOException {
        var saved = state().receipt();
        if (saved == null || saved.checkId() != checkId || !scope.equals(saved.scope())
                || !plan.head().equals(saved.head()) || !evidenceKey().equals(saved.testKey())) return null;
        return saved.result();
    }

    Result record(long checkId, ReviewContext context, Result result, long durationMillis) throws IOException {
        var run = run(checkId, context, result.status(), durationMillis);
        var output = new Result(result.status(), run.summary() + "\n\n" + result.summary());
        var history = state().history();
        var batches = state().batches();
        var snapshot = context.snapshot(plan.head());
        if (result.status() != ReviewStatus.ERROR && snapshot != null) {
            history = new History(scope, snapshot);
            batches = new Batches(batchScope(), plan.head(), context.reusableBatches());
            if (MAPPER.writeValueAsBytes(history).length > MAX_BYTES || MAPPER.writeValueAsBytes(batches).length > MAX_BYTES) {
                throw new IOException("Review state too large");
            }
        }
        var saved = new Receipt(checkId, scope, plan.head(), evidenceKey(), output);
        if (MAPPER.writeValueAsBytes(saved).length > MAX_BYTES) throw new IOException("Receipt too large");
        var next = new State(append(run), history, batches, saved);
        byte[] bytes = MAPPER.writeValueAsBytes(next);
        if (bytes.length > MAX_STATE_BYTES) throw new IOException("Review state too large");
        write(stateFile, bytes);
        loaded = next;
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
