package io.github.prjudge.ai;

import io.github.prjudge.domain.DiffAssessment;
import io.github.prjudge.domain.ReviewScore;
import io.github.prjudge.domain.ReviewPolicy;
import io.github.prjudge.domain.ReviewStatus;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.prjudge.domain.ReviewStatus.*;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class DiffReview {
    public static final int MAX_FILES = 100;
    private static final int MAX_SUMMARY_BYTES = 60_000;

    @FunctionalInterface
    public interface RevisionCheck {
        void verify() throws IOException, InterruptedException;
    }

    public interface Provider {
        int maxDiffBytes();
        default int maxFiles() { return MAX_FILES; }
        ProviderProfile profile();

        default List<String> primaryRows(List<String> categories) {
            return categories;
        }

        List<ReviewBatch> prepare(List<Patch> patches, List<String> rows, RevisionCheck revision, ReviewContext context)
                throws IOException, InterruptedException;

        default void resolveGaps(List<Patch> source, List<ReviewBatch> batches, List<Map<String, Note>> answers,
                                 RevisionCheck revision, ReviewContext context) throws IOException, InterruptedException {
            // Single-pass providers have no omitted batches to consult.
        }
    }

    public interface BaselineProvider extends Provider {
        Provider forBaseline();
    }

    @FunctionalInterface
    public interface Model extends Provider {
        default List<ReviewBatch> prepare(List<Patch> patches, List<String> rows, RevisionCheck revision, ReviewContext context) {
            var ids = ReviewBatch.primaryIds(rows, patches.size());
            return List.of(ReviewBatch.files(patches, () -> inspect(patches, ids)));
        }

        Map<String, Note> inspect(List<Patch> patches, List<String> rows) throws IOException, InterruptedException;

        default int maxDiffBytes() {
            return Patch.LOCAL_LIMIT_BYTES;
        }

        default ProviderProfile profile() {
            return ProviderProfile.local("embedded-v1");
        }
    }

    /** Only fixed messages from the adapter may reach the report. */
    static final class ModelError extends IOException {
        ModelError(String safeMessage) {
            super(safeMessage);
        }
    }

    public record Note(String score, int file, String evidence, String fix, String cause) {
        public Note(String score, int file, String evidence, String fix) {
            this(score, file, evidence, fix, "");
        }

        Note atFile(int number) {
            return new Note(score, number, evidence, fix, cause);
        }

        public ReviewScore rating() {
            return ReviewScore.fromCode(score);
        }

        boolean finding() {
            return rating().finding();
        }

        boolean needsVerification() {
            return finding() || rating() == ReviewScore.UNVERIFIED;
        }

        public Note {
            if (cause == null || cause.length() > 96) throw new IllegalArgumentException("Invalid cause");
            ReviewScore rating = ReviewScore.fromCode(score);
            if (rating == ReviewScore.EXCELLENT || file < 0 || evidence.isBlank()
                    || evidence.strip().equals("?") || evidence.length() > 512 || fix == null || fix.length() > 320) {
                throw new IllegalArgumentException("Invalid assessment");
            }
            if (rating.finding() && (file == 0 || fix.isBlank())) {
                throw new IllegalArgumentException("Finding needs a file and correction");
            }
        }
    }

    public record Result(ReviewStatus status, String summary) {
        public String title() {
            return titleFor(status);
        }

        public static boolean retryable(String title) {
            return title.equals(titleFor(ERROR)) || title.equals(titleFor(STALE));
        }

        private static String titleFor(ReviewStatus status) {
            return switch (status) {
                case APPROVED -> "🟢 No findings";
                case CHANGES_REQUIRED -> "🟡 Improvements suggested";
                case FAILED -> "🔴 Defect found";
                case STALE -> "🔵 Revision changed";
                case ERROR -> "🔵 Analysis unavailable";
                default -> "🔵 Incomplete evidence";
            };
        }
    }

    private final Provider model;
    private final Integer baselineGenerationLimit;

    public static DiffReview baseline(BaselineProvider model, int generationLimit) {
        if (generationLimit <= 0) throw new IllegalArgumentException("Expected a positive generation limit");
        return new DiffReview(model.forBaseline(), generationLimit);
    }

    public DiffReview(Model model) {
        this((Provider) model);
    }

    public DiffReview(Provider model) {
        this(model, null);
    }

    private DiffReview(Provider model, Integer baselineGenerationLimit) {
        this.model = model;
        this.baselineGenerationLimit = baselineGenerationLimit;
    }

    public ProviderProfile profile() {
        return model.profile();
    }

    public String engine() {
        return profile().engine();
    }

    public Result reviewGitDiff(ReviewPolicy policy, InputStream input) throws IOException, InterruptedException {
        return review(policy, Patch.readGitDiff(input, model.maxDiffBytes()));
    }

    public Result review(ReviewPolicy policy, List<Patch> patches) throws InterruptedException {
        return review(policy, patches, () -> {});
    }

    public Result review(ReviewPolicy policy, List<Patch> patches, RevisionCheck revision) throws InterruptedException {
        return review(policy, patches, revision, new ReviewContext());
    }

    public Result review(ReviewPolicy policy, List<Patch> patches, RevisionCheck revision, ReviewContext context)
            throws InterruptedException {
        if (patches.isEmpty() || patches.size() > model.maxFiles()) {
            return new Result(UNVERIFIED, "Provide 1–" + model.maxFiles() + " changed files.");
        }
        var files = patches.stream().map(Patch::file).toList();
        if (Set.copyOf(files).size() != files.size()) return new Result(UNVERIFIED, "Duplicate patch paths.");
        long bytes = patches.stream().mapToLong(Patch::sizeBytes).sum();
        int limitBytes = model.maxDiffBytes();
        if (bytes > limitBytes) {
            return new Result(UNVERIFIED, "The complete diff exceeds the review limit of " + (limitBytes / 1024) + " KiB.");
        }
        var source = patches.stream().filter(patch -> !patch.image()).toList();
        if (source.isEmpty()) return new Result(UNVERIFIED, "No reviewable text patch was supplied.");
        for (Patch patch : source) {
            if (patch.text().isBlank()) {
                return new Result(UNVERIFIED, "Missing or incomplete patch · " + Feedback.plain(patch.file()));
            }
        }
        if (!policy.budgets().isEmpty()) {
            return new Result(UNVERIFIED, "Provide candidate measurements through the budget evaluator.");
        }
        try {
            var ids = policy.requiredRows();
            context.begin(source);
            var batches = model.prepare(source, ids, revision, context);
            if (!ReviewBatch.covers(source, batches)) return new Result(UNVERIFIED, "Incomplete batch coverage.");
            if (baselineGenerationLimit != null && batches.size() > baselineGenerationLimit) {
                return new Result(UNVERIFIED, "Baseline needs " + batches.size() + " generations. No generation started.");
            }
            var feedback = new Feedback(source, new DiffAssessment(policy));
            var answers = collectAnswers(batches, ids, feedback.paths(), revision);
            if (batches.size() > 1) model.resolveGaps(source, batches, answers, revision, context);
            return decide(policy, patches, feedback, context, batches, answers);
        } catch (ReviewBatch.Limit limit) {
            return new Result(UNVERIFIED, limit.getMessage());
        } catch (ModelError failure) {
            return new Result(ERROR, failure.getMessage());
        } catch (IOException unavailable) {
            return new Result(ERROR, "Review unavailable. Check the model service, connection and input size.");
        } catch (RuntimeException invalid) {
            return new Result(ERROR, "Invalid structured feedback. Retry the analysis or split the diff.");
        }
    }

    private List<Map<String, Note>> collectAnswers(List<ReviewBatch> batches, List<String> ids,
                                                   List<String> paths, RevisionCheck revision)
            throws IOException, InterruptedException {
        var primary = model.primaryRows(ids);
        var interactions = Set.copyOf(ids);
        var answers = new ArrayList<Map<String, Note>>();
        for (var batch : batches) {
            if (Thread.interrupted()) throw new InterruptedException();
            revision.verify();
            var notes = batch.request().run();
            // Missing F rows are reported against the affected paths while keeping any confirmed defects.
            var criteria = batch.crossCheck() ? interactions : primary;
            var allowed = batch.crossCheck() ? interactions : Set.copyOf(ReviewBatch.primaryIds(primary, batch.patches().size()));
            if (!allowed.containsAll(notes.keySet()) || !notes.keySet().containsAll(criteria)) {
                throw new ReviewBatch.Limit("Incomplete criterion coverage in review batch " + (answers.size() + 1));
            }
            if (notes.values().stream().anyMatch(note -> note.file() > batch.patches().size())) {
                throw new IllegalArgumentException("Unknown batch file");
            }
            answers.add(batch.globalReferences(notes, paths));
        }
        return answers;
    }

    private Result decide(ReviewPolicy policy, List<Patch> patches, Feedback feedback, ReviewContext context,
                          List<ReviewBatch> batches, List<Map<String, Note>> answers) {
        var ids = policy.requiredRows();
        for (int index = 0; index < batches.size(); index++) {
            feedback.addBatch(batches.get(index), answers.get(index), context);
        }
        var decision = feedback.decide();
        String summary = feedback.render(decision, ids, patches, context);
        if (summary.getBytes(UTF_8).length > MAX_SUMMARY_BYTES) {
            if (baselineGenerationLimit == null) return new Result(ERROR, "Feedback exceeds the output limit.");
            // Local scans keep every observation in JSON independently of the GitHub summary limit.
            summary = feedback.compactBaseline(ids);
        }
        if (decision.status() != ERROR) context.complete();
        return new Result(decision.status(), summary);
    }
}
