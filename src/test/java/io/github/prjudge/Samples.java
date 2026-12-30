package io.github.prjudge;

import io.github.prjudge.domain.*;
import io.github.prjudge.domain.ReviewReport.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class Samples {
    public static final String BASE = "ab".repeat(20);
    public static final String HEAD = "cd".repeat(20);
    public static final ReviewPolicy POLICY = new ReviewPolicy(true, Map.of());
    public static final ReviewPlan PLAN = new ReviewPlan(41, 7, BASE, HEAD, List.of("src/App.java"), POLICY);

    private Samples() {}

    public static Map<String, Observation> passingRows(boolean web) {
        var rows = new LinkedHashMap<String, Observation>();
        for (int i = 1; i <= 16; i++) rows.put("Q%02d".formatted(i), passing("Q" + i));
        if (web) {
            for (int i = 1; i <= 10; i++) rows.put("A%02d".formatted(i), passing("A" + i));
        }
        return rows;
    }

    private static Observation passing(String reference) {
        return new Observation("2", "Synthetic observation " + reference, "");
    }

    public static String approval(ReviewPlan plan) {
        var session = new ReviewSession(plan);
        var change = new Change(plan.files(), passingRows(plan.policy().web()));
        return Json.MAPPER.writeValueAsString(new ReviewReport(session.key(), List.of(change), Map.of()));
    }
}
