package io.github.prjudge.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public record ReviewReport(String reviewKey, List<Change> changes, Map<String, Measurement> measurements) {
    public ReviewReport {
        changes = List.copyOf(changes);
        measurements = Map.copyOf(measurements);
    }

    public record Change(List<String> files, Map<String, Observation> rows) {
        public Change {
            files = List.copyOf(files);
            rows = Map.copyOf(rows);
        }
    }

    public record Observation(String score, String evidence, String challenge) {
        public Observation {
            if (ReviewScore.EXCELLENT.code().equals(score)
                    && (challenge == null || challenge.isBlank() || challenge.equals(evidence))) {
                score = ReviewScore.PASS.code();
            }
        }
    }

    public record Measurement(String unit, BigDecimal base, BigDecimal candidate, String evidence) {}
}
