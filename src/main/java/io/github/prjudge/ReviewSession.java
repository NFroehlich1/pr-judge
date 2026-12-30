package io.github.prjudge;

import io.github.prjudge.domain.Decision;
import io.github.prjudge.domain.ReviewJudge;
import io.github.prjudge.domain.ReviewPlan;
import io.github.prjudge.domain.ReviewReport;
import io.github.prjudge.domain.ReviewReport.*;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;

import static io.github.prjudge.Json.MAPPER;

public final class ReviewSession {
    private static final String EVALUATOR_VERSION = "3";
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
        var changes = json.putArray("changes");
        for (var files : templateGroups()) {
            var change = changes.addObject();
            change.set("files", MAPPER.valueToTree(files));
            change.set("rows", MAPPER.valueToTree(rows));
        }
        json.set("measurements", MAPPER.valueToTree(metrics));
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(json);
    }

    private List<List<String>> templateGroups() {
        var manifests = plan.files().stream().filter(ReviewJudge::isDependencyFile).toList();
        if (manifests.size() < 2) return List.of(plan.files());
        var groups = new ArrayList<List<String>>();
        for (String file : manifests) groups.add(new ArrayList<>(List.of(file)));
        for (String file : plan.files()) {
            if (!ReviewJudge.isDependencyFile(file)) groups.getFirst().add(file);
        }
        return groups;
    }

    public Decision evaluate(String report) {
        return new ReviewJudge().evaluate(plan, key, MAPPER.readValue(report, ReviewReport.class));
    }
}
