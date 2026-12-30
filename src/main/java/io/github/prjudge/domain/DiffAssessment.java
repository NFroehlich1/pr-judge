package io.github.prjudge.domain;

import io.github.prjudge.domain.ReviewReport.Change;
import io.github.prjudge.domain.ReviewReport.Observation;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One static change. Only primary evidence can cover a file or satisfy a required comparison. */
public final class DiffAssessment {
    private final ReviewPolicy policy;
    private final Set<String> cited = new LinkedHashSet<>();
    private final Set<String> compared = new LinkedHashSet<>();
    private final Map<String, Observation> scores = new LinkedHashMap<>();

    public DiffAssessment(ReviewPolicy policy) {
        this.policy = policy;
    }

    public void primary(List<String> files, Set<String> citations, Map<String, Observation> rows,
                        Set<String> dependencyCitations) {
        if (!files.containsAll(dependencyCitations)) throw new IllegalArgumentException("Unrelated dependency");
        if (!files.containsAll(citations)) throw new IllegalArgumentException("Unrelated citation");
        compared.addAll(dependencyCitations);
        cited.addAll(citations);
        var manifests = files.stream().filter(ReviewJudge::isDependencyFile).toList();
        for (String id : policy.requiredRows()) {
            var row = rows.get(id);
            if (row == null) row = gap("Missing primary observation.");
            if (rating(row) == ReviewScore.NOT_APPLICABLE) {
                String requirement = ReviewJudge.exclusionGap(policy, id, !manifests.isEmpty());
                if (requirement != null) row = gap(id + " " + requirement);
            }
            include(id, row);
        }
        if (!dependencyCitations.containsAll(manifests)) {
            include("Q15", gap("Missing file-specific dependency comparison."));
        }
        if (!citations.containsAll(files)) include("Q01", gap("Missing primary file evidence."));
    }

    public void interactions(Map<String, Observation> rows) {
        for (String id : policy.requiredRows()) {
            var row = rows.get(id);
            if (row == null) row = gap("Missing interaction assessment.");
            var score = rating(row);
            if (score.finding() || score == ReviewScore.UNVERIFIED) include(id, row);
        }
    }

    private void include(String id, Observation row) {
        scores.merge(id, row, (prior, next) -> rating(next).moreSevereThan(rating(prior)) ? next : prior);
    }

    private static Observation gap(String reason) {
        return new Observation(ReviewScore.UNVERIFIED.code(), reason, "");
    }

    private static ReviewScore rating(Observation row) {
        return ReviewScore.fromCode(row.score());
    }

    public Observation score(String id) {
        return scores.get(id);
    }

    public Decision decide(List<String> expectedFiles) {
        var change = new Change(List.copyOf(cited), scores);
        return new ReviewJudge().assess(policy, expectedFiles, List.of(change), Map.of(), compared);
    }
}
