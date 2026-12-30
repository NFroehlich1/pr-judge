package io.github.prjudge;

import io.github.prjudge.domain.*;
import io.github.prjudge.domain.ReviewPolicy.*;
import io.github.prjudge.domain.ReviewReport.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.*;

import static io.github.prjudge.Json.MAPPER;
import static io.github.prjudge.Samples.*;
import static io.github.prjudge.domain.ReviewStatus.*;
import static org.junit.jupiter.api.Assertions.*;

class ReviewSessionTest {
    private final ReviewSession session = new ReviewSession(PLAN);

    @Test
    void templateCannotAuthorizeItsOwnChange() {
        assertEquals(UNVERIFIED, session.evaluate(session.template()).status());
        assertEquals(APPROVED, session.evaluate(approval(PLAN)).status());
    }

    @Test
    void everyRequiredRowIndependentlyBlocksMissingOrWeakEvidence() {
        for (String id : passingRows(true).keySet()) {
            for (String score : List.of("0", "1", "?", "2", "3", "N/A", "missing")) {
                var rows = passingRows(true);
                rows.put(id, new Observation(score, "", ""));
                if (score.equals("missing")) rows.remove(id);
                var report = new ReviewReport(session.key(), List.of(new Change(PLAN.files(), rows)), Map.of());
                var status = session.evaluate(MAPPER.writeValueAsString(report)).status();
                assertFalse(status.allowsMerge(), id + " " + score);
            }
        }
    }

    @Test
    void anyIdentityOrPolicyChangeInvalidatesEvidence() {
        String report = approval(PLAN);
        var nonWebPolicy = new ReviewPolicy(false, Map.of());
        for (ReviewPlan changed : List.of(
                new ReviewPlan(42, 7, BASE, HEAD, PLAN.files(), POLICY),
                new ReviewPlan(41, 8, BASE, HEAD, PLAN.files(), POLICY),
                new ReviewPlan(41, 7, HEAD, HEAD, PLAN.files(), POLICY),
                new ReviewPlan(41, 7, BASE, BASE, PLAN.files(), POLICY),
                new ReviewPlan(41, 7, BASE, HEAD, List.of("README.md"), POLICY),
                new ReviewPlan(41, 7, BASE, HEAD, PLAN.files(), nonWebPolicy))) {
            assertEquals(STALE, new ReviewSession(changed).evaluate(report).status());
        }
    }

    @Test
    void aDependencyFileCannotExcludeItsReview() {
        var plan = new ReviewPlan(41, 7, BASE, HEAD, List.of("module/pom.xml"), POLICY);
        var review = new ReviewSession(plan);
        var rows = passingRows(true);
        rows.put("Q15", new Observation("N/A", "Only metadata", ""));
        var report = new ReviewReport(review.key(), List.of(new Change(plan.files(), rows)), Map.of());
        assertEquals(UNVERIFIED, review.evaluate(MAPPER.writeValueAsString(report)).status());
    }

    @Test
    void manualReportsNeedAnIndependentComparisonPerManifest() {
        var files = List.of("web/package.json", "server/pom.xml", "README.md");
        var plan = new ReviewPlan(41, 7, BASE, HEAD, files, POLICY);
        var review = new ReviewSession(plan);
        assertEquals(UNVERIFIED, review.evaluate(approval(plan)).status());
        var template = MAPPER.readTree(review.template()).path("changes");
        assertEquals(2, template.size());
        var changes = new ArrayList<Change>();
        for (var entry : template) {
            var paths = entry.path("files").valueStream().map(node -> node.asString()).toList();
            var observations = passingRows(true);
            observations.put("Q15", new Observation("2", "Compared " + paths.getFirst(), ""));
            changes.add(new Change(paths, observations));
        }
        var separate = new ReviewReport(review.key(), changes, Map.of());
        assertEquals(APPROVED, review.evaluate(MAPPER.writeValueAsString(separate)).status());
    }

    @Test
    void everyChangedFileNeedsAnAssessment() {
        var plan = new ReviewPlan(41, 7, BASE, HEAD, List.of("src/App.java", "config.yml"), POLICY);
        var judge = new ReviewJudge();
        var partial = new Change(PLAN.files(), passingRows(true));
        var report = new ReviewReport("test", List.of(partial), Map.of());
        assertEquals(UNVERIFIED, judge.evaluate(plan, "test", report).status());
        var outside = new Change(List.of("outside"), passingRows(true));
        var invalid = new ReviewReport("test", List.of(outside), Map.of());
        assertEquals(ERROR, judge.evaluate(plan, "test", invalid).status());
    }

    @Test
    void distinctChallengeIsRequiredForExcellence() {
        assertEquals("2", new Observation("3", "Example", "Example").score());
        assertEquals("2", new Observation("3", "Example", "").score());
        assertEquals("3", new Observation("3", "Example", "Separate boundary").score());
    }

    @Test
    void acceptsLegacyPolicyWithoutUsingReviewerIds() {
        var loaded = MAPPER.readValue("{\"reviewers\":[72],\"web\":true,\"budgets\":{}}", ReviewPolicy.class);
        assertEquals(POLICY, loaded);
        assertFalse(MAPPER.writeValueAsString(loaded).contains("reviewers"));
    }

    @Test
    void rejectAmbiguousOrUnexpectedInput() {
        String report = approval(PLAN);
        assertThrows(RuntimeException.class, () -> session.evaluate(report + "{}"));
        assertThrows(RuntimeException.class, () -> session.evaluate("{\"changes\": []," + report.substring(1)));
        assertThrows(RuntimeException.class, () -> session.evaluate("{\"approved\": true," + report.substring(1)));
        assertThrows(RuntimeException.class, () -> session.evaluate("[".repeat(100) + "]".repeat(100)));
        assertThrows(RuntimeException.class, () -> MAPPER.readValue(
                "{\"reviewers\":[72],\"budgets\":{}}", ReviewPolicy.class));
    }

    @ParameterizedTest
    @CsvSource({"MAXIMUM,255,APPROVED", "MAXIMUM,256,APPROVED", "MAXIMUM,258,FAILED",
            "MINIMUM,255,FAILED", "MINIMUM,256,APPROVED", "MINIMUM,258,APPROVED"})
    void combinedBudgetUsesActualCandidate(Bound bound, int value, ReviewStatus expected) {
        var budget = new Budget("KiB", bound, BigDecimal.valueOf(256), "v1", BigDecimal.valueOf(250));
        var policy = new ReviewPolicy(false, Map.of("board.flash", budget));
        var plan = new ReviewPlan(41, 7, BASE, HEAD, PLAN.files(), policy);
        var review = new ReviewSession(plan);
        var change = new Change(plan.files(), passingRows(false));
        var observation = new Measurement("KiB", BigDecimal.valueOf(252), BigDecimal.valueOf(value), "linked build");
        var report = new ReviewReport(review.key(), List.of(change), Map.of("board.flash", observation));
        assertEquals(expected, review.evaluate(MAPPER.writeValueAsString(report)).status());
        var missing = new ReviewReport(review.key(), List.of(change), Map.of());
        assertEquals(UNVERIFIED, review.evaluate(MAPPER.writeValueAsString(missing)).status());
    }
}
