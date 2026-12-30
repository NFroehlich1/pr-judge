package io.github.prjudge.github;

import io.github.prjudge.ai.OpenAiReview;
import io.github.prjudge.ai.DiffReview;
import io.github.prjudge.ai.Patch;
import io.github.prjudge.ai.ReviewContext.Issue;
import io.github.prjudge.ai.ReviewContext.Snapshot;
import io.github.prjudge.domain.ReviewPlan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.prjudge.Json.MAPPER;
import static io.github.prjudge.Samples.*;
import static io.github.prjudge.github.EvidenceLog.State.*;
import static org.junit.jupiter.api.Assertions.*;

class EvidenceStoreTest {
    private static final String FILE = "src/App.java";
    private static final String CAUSE = "missing-unit";
    private static final Issue ISSUE = new Issue(FILE, "Q03",
            new DiffReview.Note("1", 1, "Duration is ambiguous", "Include units", CAUSE));
    private static final Snapshot OPEN = new Snapshot(HEAD, Map.of(FILE, "first"), List.of(ISSUE));
    private static final Snapshot FIXED = new Snapshot(BASE, Map.of(FILE, "second"), List.of());
    private static final String SCOPE = "review-scope";

    @Test
    void lifecycleRequiresExplicitProofAndPreservesRegressions() {
        var history = new EvidenceLog(List.of());
        assertEquals(NEW, history.changes(SCOPE, null, OPEN, Map.of()).getFirst().state());
        assertEquals(PERSISTENT, history.changes(SCOPE, OPEN, OPEN, Map.of()).getFirst().state());
        assertTrue(history.changes(SCOPE, OPEN, null, Map.of()).isEmpty());
        var removed = new Snapshot(BASE, Map.of(), List.of());
        assertEquals(LEFT_SCOPE, history.changes(SCOPE, OPEN, removed, Map.of()).getFirst().state());
        var resolution = history.changes(SCOPE, OPEN, FIXED, Map.of(ISSUE, "Unit now explicit"));
        assertEquals(RESOLVED, resolution.getFirst().state());
        var fixed = new EvidenceLog.Run(1, SCOPE, BASE, HEAD, "policy", "engine", "", null, "",
                io.github.prjudge.domain.ReviewStatus.APPROVED, 12L, List.of(), FIXED.hashes(), List.of(), resolution, true);
        history = history.append(fixed);
        assertEquals(REGRESSED, history.changes(SCOPE, FIXED, OPEN, Map.of()).getFirst().state());
        assertEquals(NEW, history.changes("different", null, OPEN, Map.of()).getFirst().state());
    }

    @Test
    void detectionUsesOnlyIndependentLabelsForThisExactRun(@TempDir Path dir) throws Exception {
        var store = new ReviewStore(dir, PLAN, OpenAiReview.PROFILE.engine());
        var run = review(store);
        var expected = Set.of(new EvidenceReport.Label(FILE, "Q03", CAUSE),
                new EvidenceReport.Label(FILE, "Q04", "unclear-name"));
        assertNull(new EvidenceReport.Benchmark("stale", expected).compare(run));
        var benchmark = new EvidenceReport.Benchmark(run.contextHash(), expected);
        assertEquals(new EvidenceReport.Detection(1, 1, 2), benchmark.compare(run));
        assertThrows(IllegalArgumentException.class, () -> new EvidenceReport.Benchmark(run.contextHash(),
                Set.of(new EvidenceReport.Label(FILE, "Q03", ""))));
    }

    @Test
    void incompleteObservationsCannotProduceDetectionMetrics(@TempDir Path dir) throws Exception {
        var store = new ReviewStore(dir, PLAN, OpenAiReview.PROFILE.engine());
        var context = store.load();
        var judge = new DiffReview((files, ids) -> {
            var rows = new java.util.LinkedHashMap<String, DiffReview.Note>();
            for (String id : ids) rows.put(id, new DiffReview.Note("2", 1, "Checked fixture", ""));
            rows.put("Q10", new DiffReview.Note("?", 0, "Missing timing evidence", ""));
            return rows;
        });
        var result = judge.review(POLICY, List.of(new Patch(FILE, "+int timeout;")), () -> {}, context);
        var run = store.run(2, context, result.status(), 5);
        assertTrue(run.complete(), "The patch inventory itself is complete");
        assertNull(new EvidenceReport.Benchmark(run.contextHash(), Set.of()).compare(run));
    }

    @Test
    void immutableCommitsAndEscapedOutputProtectTheLocalReport(@TempDir Path dir) throws Exception {
        var checkout = Files.createDirectory(dir.resolve("repo"));
        git(checkout, "init", "-q");
        Files.writeString(checkout.resolve("a.js"), "import './b.js';");
        Files.writeString(checkout.resolve("b.js"), "import './a.js';");
        Files.writeString(checkout.resolve("Controller.java"), "class Controller { Service service; }");
        Files.writeString(checkout.resolve("Service.java"), "class Service {}");
        git(checkout, "add", ".");
        git(checkout, "commit", "-qm", "Baseline");
        String base = git(checkout, "rev-parse", "HEAD");
        Files.createDirectories(checkout.resolve("src"));
        Files.writeString(checkout.resolve(FILE), "class App { int timeout; }");
        git(checkout, "add", ".");
        git(checkout, "commit", "-qm", "Candidate");
        String head = git(checkout, "rev-parse", "HEAD");
        Files.writeString(checkout.resolve("a.js"), "dirty worktree");
        var plan = new ReviewPlan(41, 7, base, head, List.of(FILE), POLICY);
        var store = new ReviewStore(dir, plan, OpenAiReview.PROFILE.engine());
        var run = review(store);
        var report = EvidenceReport.export(plan, checkout, dir);
        String html = Files.readString(report);
        assertTrue(html.contains(run.contextHash()));
        assertFalse(html.contains("dirty worktree"));
        assertFalse(html.contains("class Service"));
        assertFalse(html.contains("/*REPORT_DATA*/"));
        var json = MAPPER.readTree(Files.readAllBytes(dir.resolve("report-41-7.json")));
        assertEquals("b.js", json.at("/baseline/dependencies/a.js/0").asString());
        assertEquals("Service.java", json.at("/baseline/dependencies/Controller.java/0").asString());
        assertEquals(4, json.at("/baseline/fileHashes").size());
        assertEquals(5, json.at("/candidate/fileHashes").size());
        assertNotEquals(json.at("/baseline/dependencyHash"), json.at("/candidate/dependencyHash"));
        assertTrue(json.path("detection").isNull());
        assertThrows(IOException.class, () -> RepositoryIndex.inspect(checkout, HEAD, "test"));
        assertFalse(EvidenceReport.html("</script><script>alert(1)").contains("</script><script>alert(1)"));
    }

    @Test
    void historicalSnapshotIsExplicitlyPartialAndBoundToHead(@TempDir Path dir) throws Exception {
        var store = new ReviewStore(dir, PLAN, OpenAiReview.PROFILE.engine());
        var run = review(store);
        var legacy = store.importSnapshot();
        assertFalse(legacy.complete());
        assertNull(legacy.durationMillis());
        assertEquals(1, legacy.findings().size());
        assertEquals(EvidenceLog.State.OPEN, legacy.findings().getFirst().state());
        var changed = new ReviewPlan(41, 7, BASE, "a1".repeat(20), List.of(FILE), POLICY);
        var other = new ReviewStore(dir, changed, OpenAiReview.PROFILE.engine());
        assertFalse(other.matches(run));
        assertThrows(IOException.class, other::importSnapshot);
    }

    @Test
    void upgradeReadsLegacyArchiveOnceAndIgnoresLaterLegacyChanges(@TempDir Path dir) throws Exception {
        var legacy = dir.resolve("evidence-41-7.json");
        var first = new ReviewStore(dir, PLAN, OpenAiReview.PROFILE.engine());
        var run = first.run(9, first.load(), io.github.prjudge.domain.ReviewStatus.ERROR, 5L);
        Files.write(legacy, MAPPER.writeValueAsBytes(new EvidenceLog(List.of(run))));
        var upgraded = new ReviewStore(dir, PLAN, OpenAiReview.PROFILE.engine());
        assertEquals(List.of(run), upgraded.archive().runs());
        review(upgraded);
        Files.writeString(legacy, "broken");
        var reopened = new ReviewStore(dir, PLAN, OpenAiReview.PROFILE.engine());
        assertEquals(2, reopened.archive().runs().size());
        assertEquals(1, reopened.previous().open().size());
    }

    @Test
    void conflictingRowsRetainBlockersOnlyOnTheirAssignedFileAfterRestart(@TempDir Path dir) throws Exception {
        var plan = new ReviewPlan(41, 7, BASE, HEAD, List.of("Banner.java", "Billing.java"), POLICY);
        var store = new ReviewStore(dir, plan, OpenAiReview.PROFILE.engine());
        var context = store.load();
        var reviewer = new DiffReview((files, ids) -> {
            var notes = new java.util.LinkedHashMap<String, DiffReview.Note>();
            for (String id : ids) notes.put(id, new DiffReview.Note("2", 1, "Reviewed.", ""));
            notes.put("F2", new DiffReview.Note("0", 1, "Tax omitted.", "Add tax."));
            return notes;
        });
        var patches = List.of(new Patch("Banner.java", "+return 42;"), new Patch("Billing.java", "+return total;"));
        var result = reviewer.review(POLICY, patches, () -> {}, context);
        store.record(100, context, result, 10);
        var next = new ReviewPlan(41, 7, BASE, "a1".repeat(20), plan.files(), POLICY);
        var reopened = new ReviewStore(dir, next, OpenAiReview.PROFILE.engine());
        assertFalse(reopened.archive().runs().getLast().complete());
        assertEquals(1, reopened.previous().open().size());
        assertEquals("Billing.java", reopened.previous().open().getFirst().path());
    }

    @Test
    void reopenedStateReadsTheSameReceiptHistoryAndArchive(@TempDir Path dir) throws Exception {
        var store = new ReviewStore(dir, PLAN, OpenAiReview.PROFILE.engine());
        var run = review(store);
        var reopened = new ReviewStore(dir, PLAN, OpenAiReview.PROFILE.engine());
        assertEquals(List.of(run), reopened.archive().runs());
        assertEquals(1, reopened.previous().open().size());
        assertEquals(run.status(), reopened.pending(1).status());
        assertNull(reopened.pending(2));
        // A failed replacement must keep the previous state intact.
        var oversized = new DiffReview.Result(run.status(), "x".repeat(1024 * 1024));
        assertThrows(IOException.class, () -> reopened.record(2, reopened.load(), oversized, 10));
        var after = new ReviewStore(dir, PLAN, OpenAiReview.PROFILE.engine());
        assertEquals(List.of(run), after.archive().runs());
        assertEquals(run.status(), after.pending(1).status());
        assertNull(after.pending(2));
    }

    @Test
    void retainedHistoryIsBoundedAndPrivate(@TempDir Path dir) throws Exception {
        var store = new ReviewStore(dir, PLAN, OpenAiReview.PROFILE.engine());
        var run = review(store);
        var log = store.archive();
        for (int i = 0; i < 30; i++) log = log.append(run);
        assertEquals(24, log.runs().size());
        assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(
                Files.getPosixFilePermissions(dir.resolve("state-41-7.json"))));
    }

    private EvidenceLog.Run review(ReviewStore store) throws Exception {
        var context = store.load();
        var reviewer = new DiffReview((patches, ids) -> {
            var notes = new java.util.LinkedHashMap<String, DiffReview.Note>();
            for (var id : ids) notes.put(id, new DiffReview.Note("2", 1, "Checked fixture", ""));
            notes.put("Q03", ISSUE.note());
            return notes;
        });
        var result = reviewer.review(POLICY, List.of(new Patch(FILE, "+int timeout;")), () -> {}, context);
        store.record(1, context, result, 10L);
        return store.archive().runs().getLast();
    }

    @Test
    void movingHeadDuringBaselineCannotPublishAResult(@TempDir Path dir) throws Exception {
        Path checkout = committedRepository(dir, "api.py", "return 42");
        var changing = new DiffReview((files, rows) -> {
            git(checkout, "commit", "--allow-empty", "-qm", "Move HEAD");
            return Map.of();
        });
        var result = BaselineScan.scan(checkout, dir, changing);
        assertEquals(io.github.prjudge.domain.ReviewStatus.STALE, result.status());
        try (var entries = Files.list(dir)) {
            assertTrue(entries.noneMatch(file -> file.toString().endsWith(".json")));
        }
    }
}
