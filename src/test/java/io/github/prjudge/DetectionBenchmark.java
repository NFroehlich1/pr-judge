package io.github.prjudge;

import io.github.prjudge.ai.DiffReview;
import io.github.prjudge.ai.Ollama;
import io.github.prjudge.ai.OpenAiReview;
import io.github.prjudge.ai.Patch;
import io.github.prjudge.ai.ReviewContext;
import io.github.prjudge.domain.ReviewScore;
import io.github.prjudge.domain.ReviewStatus;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static io.github.prjudge.Samples.POLICY;

/** Explicit developer command. No live calls in Maven tests or the polling worker. */
public final class DetectionBenchmark {
    private record Example(String path, String before, String regression, String equivalent,
                           Set<String> expectedCategories) {
        Patch patch(String replacement) {
            return new Patch(path, "@@ -1 +1 @@\n-" + before + "\n+" + replacement);
        }
    }

    // Preserve keyword parameters and language-version compatibility in the controls.
    // Expected labels stay local, independent of the model response.
    private static final List<Example> CASES = List.of(
            new Example("Expiry.java",
                    "boolean expired(long now, long deadline) { return now >= deadline; }",
                    "boolean expired(long now, long deadline) { return deadline < now; }",
                    "boolean expired(long now, long deadline) { return deadline <= now; }",
                    Set.of("Q01", "Q10")),
            new Example("delay.js",
                    "export function toMillis(seconds) { return seconds * 1000; }",
                    "export function toMillis(seconds) { return seconds * 100; }",
                    "export function toMillis(seconds) { return seconds * 1000.0; }",
                    Set.of("Q01", "Q10")),
            new Example("balance.py",
                    "def remaining(total, used): return total - used",
                    "def remaining(total, used): return used - total",
                    "def remaining(total, used): return (total - used)",
                    Set.of("Q01")));

    private final DiffReview review;
    private int detected;
    private int falseApprovals;
    private int cleanApprovals;
    private int inconclusive;

    private DetectionBenchmark(DiffReview review) {
        this.review = review;
    }

    public static void main(String[] args) throws InterruptedException, java.io.IOException {
        DiffReview.Provider provider;
        if (args.length == 1 && args[0].equals("--ollama")) provider = new Ollama();
        else if (args.length == 2 && args[0].equals("--openai")) provider = OpenAiReview.fromKeyFile(Path.of(args[1]));
        else throw new IllegalArgumentException("Use --ollama or --openai ABSOLUTE_KEY_FILE");
        new DetectionBenchmark(new DiffReview(provider)).run();
    }

    private void run() throws InterruptedException {
        System.out.println(review.engine());
        for (var example : CASES) {
            evaluate(example, example.regression());
            evaluate(example, example.equivalent());
        }
        System.out.printf("Expected category defects %d/%d, false approvals %d, clean approvals %d/%d, inconclusive %d%n",
                detected, CASES.size(), falseApprovals, cleanApprovals, CASES.size(), inconclusive);
    }

    private void evaluate(Example example, String replacement) throws InterruptedException {
        var context = new ReviewContext();
        var patch = example.patch(replacement);
        var result = review.review(POLICY, List.of(patch), () -> {}, context);
        boolean regression = replacement.equals(example.regression());
        boolean hit = false;
        for (var row : context.observations()) {
            if (!row.result().rating().finding() && row.result().rating() != ReviewScore.UNVERIFIED) continue;
            System.out.printf("%s %s %s%n", row.criterion(), row.result().rating(), row.result().evidence());
            String category = row.criterion().substring(0, 3);
            if (row.result().rating() == ReviewScore.DEFECT && example.expectedCategories().contains(category)) hit = true;
        }
        if (regression && hit) detected++;
        if (regression && result.status().allowsMerge()) falseApprovals++;
        if (!regression && result.status().allowsMerge()) cleanApprovals++;
        if (result.status() == ReviewStatus.UNVERIFIED) inconclusive++;
        System.out.printf("%s %s -> %s%n", patch.file(), regression ? "regression" : "control", result.status());
        if (result.status() == ReviewStatus.ERROR) throw new IllegalStateException("Benchmark interrupted");
    }
}
