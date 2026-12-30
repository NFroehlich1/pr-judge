package io.github.prjudge.domain;

import java.util.ArrayList;
import java.util.List;

import static io.github.prjudge.domain.ReviewStatus.*;

final class Assessment {
    private final List<String> failures = new ArrayList<>();
    private final List<String> improvements = new ArrayList<>();
    private final List<String> gaps = new ArrayList<>();
    private final List<String> measurements = new ArrayList<>();

    void fail(String reason) {
        failures.add(reason);
    }

    void improve(String reason) {
        improvements.add(reason);
    }

    void missing(String reason) {
        gaps.add(reason);
    }

    void measured(String observation) {
        measurements.add(observation);
    }

    Decision decide() {
        var reasons = new ArrayList<>(failures);
        reasons.addAll(improvements);
        reasons.addAll(gaps);
        reasons.addAll(measurements);
        if (!failures.isEmpty()) return new Decision(FAILED, reasons);
        if (!improvements.isEmpty()) return new Decision(CHANGES_REQUIRED, reasons);
        if (!gaps.isEmpty()) return new Decision(UNVERIFIED, reasons);
        reasons.addFirst("All required observations passed.");
        return new Decision(APPROVED, reasons);
    }
}
