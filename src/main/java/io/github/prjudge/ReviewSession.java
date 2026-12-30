package io.github.prjudge;

import io.github.prjudge.domain.Decision;
import io.github.prjudge.domain.ReviewJudge;
import io.github.prjudge.domain.ReviewPlan;
import io.github.prjudge.domain.ReviewReport;
import io.github.prjudge.domain.ReviewReport.*;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;

import static io.github.prjudge.Json.MAPPER;

public final class ReviewSession {
    private static final String EVALUATOR_VERSION = "2";
    private final ReviewPlan plan;
    private final String key;

    public ReviewSession(ReviewPlan plan) {
        this.plan = plan;
        var policy = plan.policy();
        // Sorting keeps identifiers stable across JVMs with different map iteration orders.
        var identity = List.of(EVALUATOR_VERSION, plan.repositoryId(), plan.number(), plan.base(), plan.head(),
                plan.files().stream().sorted().toList(),
                policy.web(), new TreeMap<>(policy.budgets()));
        key = digest(identity);
    }

    public static String digest(Object identity) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(MAPPER.writeValueAsBytes(identity));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public String key() {
        return key;
    }

    public String template() {
        var rows = new LinkedHashMap<String, Observation>();
        for (String row : plan.policy().requiredRows()) rows.put(row, new Observation("?", "", ""));
        var metrics = new LinkedHashMap<String, Measurement>();
        plan.policy().budgets().forEach((name, budget) ->
                metrics.put(name, new Measurement(budget.unit(), null, null, "")));
        var json = MAPPER.createObjectNode().put("reviewKey", key);
        var change = json.putArray("changes").addObject();
        change.set("files", MAPPER.valueToTree(plan.files()));
        change.set("rows", MAPPER.valueToTree(rows));
        json.set("measurements", MAPPER.valueToTree(metrics));
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(json);
    }

    public Decision evaluate(String report) {
        return new ReviewJudge().evaluate(plan, key, MAPPER.readValue(report, ReviewReport.class));
    }
}
