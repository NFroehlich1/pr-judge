package io.github.prjudge.domain;

import java.util.List;
import java.util.Objects;

public record Decision(ReviewStatus status, List<String> reasons) {
    public Decision {
        Objects.requireNonNull(status);
        reasons = List.copyOf(reasons);
    }

    public static Decision stop(ReviewStatus status, String reason) {
        if (status.allowsMerge()) throw new IllegalArgumentException("Use an assessment to approve");
        return new Decision(status, List.of(reason));
    }

    public static Decision combine(List<Decision> results) {
        if (results.isEmpty()) return stop(ReviewStatus.UNVERIFIED, "No observations for this revision.");
        // Declaration order follows the documented precedence, with approval last.
        var highestPriority = results.stream().map(Decision::status).min(ReviewStatus::compareTo).orElseThrow();
        var reasons = results.stream().filter(result -> result.status() == highestPriority || !result.status().allowsMerge())
                .flatMap(result -> result.reasons().stream()).distinct().toList();
        return new Decision(highestPriority, reasons);
    }
}
