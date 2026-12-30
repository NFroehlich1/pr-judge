package io.github.prjudge.github;

import io.github.prjudge.ai.DiffReview;
import io.github.prjudge.ai.ReviewContext;
import io.github.prjudge.domain.ReviewPlan;
import io.github.prjudge.domain.ReviewScore;
import io.github.prjudge.domain.ReviewStatus;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import static io.github.prjudge.Json.MAPPER;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A local, read-only view of review decisions. Never supplies evidence to the judge. */
public final class EvidenceReport {
    private EvidenceReport() {}

    record Label(String path, String criterion, String cause) {}

    record Benchmark(String contextHash, Set<Label> expected) {
        Benchmark {
            expected = Set.copyOf(expected);
            if (expected.stream().anyMatch(item -> item.cause().isBlank() || item.path().isBlank()
                    || !ReviewContext.categoryNames().containsKey(item.criterion()))) {
                throw new IllegalArgumentException("Invalid reference finding");
            }
        }

        Detection compare(EvidenceLog.Run run) {
            if (!run.complete() || !run.contextHash().equals(contextHash)) return null;
            if (run.status() == ReviewStatus.UNVERIFIED
                    || run.observations().stream().anyMatch(row -> row.result().rating() == ReviewScore.UNVERIFIED)) return null;
            var detected = new HashSet<Label>();
            for (var finding : run.findings()) {
                if (finding.state() == EvidenceLog.State.RESOLVED || finding.state() == EvidenceLog.State.LEFT_SCOPE) continue;
                var issue = finding.issue();
                if (issue.note().cause().isBlank()) return null;
                detected.add(new Label(issue.path(), issue.category(), issue.note().cause()));
            }
            int matches = (int) detected.stream().filter(expected::contains).count();
            return new Detection(matches, detected.size(), expected.size());
        }
    }

    record Detection(int matches, int detected, int expected) {}

    public static Path export(ReviewPlan plan, Path checkout, Path directory) throws IOException, InterruptedException {
        var store = new ReviewStore(directory, plan, DiffReview.EXTERNAL_ENGINE);
        var id = plan.repositoryId() + "-" + plan.number();
        var archive = store.archive();
        var current = archive.runs().reversed().stream().filter(store::matches).findFirst();
        var run = current.isPresent() ? current.get() : store.importSnapshot();
        var base = RepositoryIndex.inspect(checkout, plan.base(), store.policyVersion());
        var head = RepositoryIndex.inspect(checkout, plan.head(), store.policyVersion());
        var benchmark = OperatorFiles.read(directory.resolve("benchmark-" + id + ".json"), Benchmark.class);
        var view = new LinkedHashMap<String, Object>();
        view.put("repository", plan.repositoryId());
        view.put("pr", plan.number());
        view.put("baseline", base);
        view.put("candidate", head);
        view.put("version", run.contextHash());
        view.put("categories", ReviewContext.categoryNames());
        view.put("validity", List.of("Repository and PR", "Base and head commit", "Policy version",
                "Reviewer version", "Test evidence", "Complete patch set"));
        view.put("current", run);
        view.put("history", archive.runs());
        view.put("cache", store.lookups());
        view.put("detection", benchmark == null ? null : benchmark.compare(run));

        if (!store.unchanged()) throw new IOException("Test evidence changed during export");
        String name = "report-" + id;
        var report = directory.resolve(name + ".html");
        OperatorFiles.write(directory.resolve("baseline-" + plan.repositoryId() + "-" + plan.base() + ".json"),
                MAPPER.writeValueAsBytes(base));
        OperatorFiles.write(directory.resolve(name + ".json"), MAPPER.writeValueAsBytes(view));
        OperatorFiles.write(report, html(view).getBytes(UTF_8));
        return report;
    }

    static String html(Object view) throws IOException {
        try (var input = EvidenceReport.class.getResourceAsStream("/evidence.html")) {
            if (input == null) throw new IOException("Missing report template");
            String json = MAPPER.writeValueAsString(view).replace("<", "\\u003c").replace(">", "\\u003e")
                    .replace("&", "\\u0026");
            return new String(input.readAllBytes(), UTF_8).replace("/*REPORT_DATA*/", json);
        }
    }
}
