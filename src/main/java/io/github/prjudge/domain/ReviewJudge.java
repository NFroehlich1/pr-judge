package io.github.prjudge.domain;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.prjudge.domain.ReviewReport.*;
import static io.github.prjudge.domain.ReviewPolicy.Budget.validAmount;
import static io.github.prjudge.domain.ReviewStatus.*;

public final class ReviewJudge {
    public Decision evaluate(ReviewPlan plan, String activeKey, ReviewReport report) {
        if (report == null || blank(report.reviewKey())) {
            return Decision.stop(UNVERIFIED, "A current report is required.");
        }
        if (!activeKey.equals(report.reviewKey())) {
            return Decision.stop(STALE, "The report refers to a different revision or policy.");
        }

        return assess(plan.policy(), plan.files(), report.changes(), report.measurements());
    }

    public Decision assess(ReviewPolicy policy, List<String> files, List<Change> changes,
                           Map<String, Measurement> measurements) {
        return assess(policy, files, changes, measurements, Set.of());
    }

    // Manual reports have a single Q15 row per change. The static reviewer also supplies
    // file-bound comparisons collected before aggregating its primary batches.
    Decision assess(ReviewPolicy policy, List<String> files, List<Change> changes,
                    Map<String, Measurement> measurements, Set<String> compared) {
        var assessment = new Assessment();
        var expectedFiles = Set.copyOf(files);
        var covered = new HashSet<String>();
        var required = Set.copyOf(policy.requiredRows());
        int number = 0;
        for (var change : changes) {
            String label = "Change " + (++number) + " ";
            if (!expectedFiles.containsAll(change.files()) || !required.containsAll(change.rows().keySet())) {
                return Decision.stop(ERROR, label + "contains an unknown file or row.");
            }
            if (change.files().isEmpty()) assessment.missing(label + "has no files.");
            var manifests = change.files().stream().filter(ReviewJudge::isDependencyFile).distinct().toList();
            if (manifests.size() > 1 && !compared.containsAll(manifests)) {
                assessment.missing(label + "needs a separate Q15 comparison for each dependency file.");
            }
            covered.addAll(change.files());
            assessRows(policy, change, label, assessment);
        }
        if (covered.isEmpty() || !covered.equals(expectedFiles)) {
            assessment.missing("Map every changed file to at least one reviewed change.");
        }
        if (!policy.budgets().keySet().containsAll(measurements.keySet())) {
            return Decision.stop(ERROR, "Unknown budget.");
        }
        policy.budgets().forEach((name, budget) ->
                assessBudget(name, budget, measurements.get(name), assessment));
        return assessment.decide();
    }

    private void assessRows(ReviewPolicy policy, Change change, String label, Assessment assessment) {
        boolean applicable = false;
        boolean dependenciesChanged = change.files().stream().anyMatch(ReviewJudge::isDependencyFile);
        for (String id : policy.requiredRows()) {
            var row = change.rows().get(id);
            String location = label + id;
            if (row == null || blank(row.score())) {
                assessment.missing(location + " needs evidence.");
                continue;
            }
            ReviewScore score = ReviewScore.fromCode(row.score());
            if (id.startsWith("Q") && score != ReviewScore.NOT_APPLICABLE) applicable = true;
            switch (score) {
                case DEFECT -> assessment.fail(location + " failed.");
                case IMPROVEMENT -> assessment.improve(location + " needs correction.");
                case PASS, EXCELLENT -> { /* Both require baseline evidence below. */ }
                case NOT_APPLICABLE -> {
                    String requirement = exclusionGap(policy, id, dependenciesChanged);
                    if (requirement != null) assessment.missing(location + " " + requirement);
                }
                case UNVERIFIED -> assessment.missing(location + " needs evidence.");
            }
            if (score != ReviewScore.UNVERIFIED && (blank(row.evidence()) || row.evidence().strip().equals("?"))) {
                assessment.missing(location + " needs a source or exclusion reason.");
            }
        }
        if (!applicable) assessment.missing(label + "has no verified baseline.");
    }

    static String exclusionGap(ReviewPolicy policy, String id, boolean dependenciesChanged) {
        if (id.equals("Q15") && dependenciesChanged) return "requires a dependency comparison.";
        if (id.equals("Q09") && policy.web()) return "must include web security.";
        if (id.equals("Q11") && !policy.budgets().isEmpty()) return "must cover configured resource budgets.";
        return null;
    }

    public static boolean isDependencyFile(String path) {
        return switch (path.substring(path.lastIndexOf('/') + 1)) {
            case "pom.xml", "build.gradle", "build.gradle.kts", "package.json", "package-lock.json",
                 "pnpm-lock.yaml", "yarn.lock", "Cargo.toml", "Cargo.lock", "go.mod", "go.sum",
                 "requirements.txt", "pyproject.toml", "poetry.lock", "uv.lock", "Dockerfile" -> true;
            default -> false;
        };
    }

    private void assessBudget(String name, ReviewPolicy.Budget budget, Measurement measurement,
                              Assessment assessment) {
        if (measurement == null || !budget.unit().equals(measurement.unit()) ||
                !validAmount(measurement.candidate())) {
            assessment.missing(name + " requires a comparable candidate measurement.");
            return;
        }
        var margin = budget.margin(measurement.candidate());
        if (margin.signum() < 0) {
            assessment.fail(name + " exceeds its budget by " + margin.abs() + " " + budget.unit() + ".");
        }
        if (!validAmount(measurement.base()) || blank(measurement.evidence()) || measurement.evidence().strip().equals("?")) {
            assessment.missing(name + " needs a base measurement and source.");
            return;
        }
        var candidate = measurement.candidate();
        assessment.measured(name + " (" + budget.unit() + ") candidate " + candidate + ", change vs base " +
                candidate.subtract(measurement.base()) + ", change vs release " + candidate.subtract(budget.reference()) +
                ", remaining margin " + margin);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
