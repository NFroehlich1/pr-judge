package io.github.prjudge.ai;

import io.github.prjudge.domain.ReviewScore;
import io.github.prjudge.ai.DiffReview.Note;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.github.prjudge.Json.MAPPER;

/** One revision. Previous observations guide the review, never supply a passing score. */
public final class ReviewContext {
    public record Issue(String path, String category, Note note) {
        String key() {
            String label = note.cause().isBlank() ? note.evidence() + "\n" + note.fix() : note.cause();
            return path + "\n" + label;
        }
    }

    public record Snapshot(String head, Map<String, String> hashes, List<Issue> open) {
        public Snapshot {
            if (!head.matches("[a-f0-9]{40}")) throw new IllegalArgumentException("Invalid prior revision");
            hashes = Map.copyOf(hashes);
            open = List.copyOf(open);
            for (var issue : open) {
                if (!hashes.containsKey(issue.path()) || !categoryNames().containsKey(issue.category())
                        || !issue.note().finding()) throw new IllegalArgumentException("Invalid previous finding");
            }
        }
    }

    public static final String FILE_CHECK = "File inspection";
    public static final String REUSED_FILE_CHECK = "Reused file inspection";

    public record Usage(int inputTokens, int outputTokens) {}

    public record Evidence(String criterion, String component, String method, Note result) {}

    private final List<Evidence> observations = new ArrayList<>();
    private final List<Usage> usage = new ArrayList<>();

    void observe(String criterion, String component, String method, Note result) {
        observations.add(new Evidence(criterion, component, method, result));
    }

    public List<Evidence> observations() {
        return List.copyOf(observations);
    }

    public Map<Issue, String> resolutions() {
        return Map.copyOf(resolved);
    }

    void generation(Usage counts) {
        usage.add(counts);
    }

    public List<Usage> usage() {
        return List.copyOf(usage);
    }

    private static final Map<String, String> LABELS = labels();

    private static Map<String, String> labels() {
        var names = new LinkedHashMap<>(Rubric.NAMES);
        names.putAll(Rubric.CRITERIA);
        return Map.copyOf(names);
    }

    public static Map<String, String> categoryNames() {
        return LABELS;
    }

    private Snapshot previous;
    private final Snapshot repositoryBaseline;
    private final Map<String, List<String>> links;
    private final String tests;
    private final Map<String, Map<String, Note>> priorBatches;
    private final Map<String, Map<String, Note>> batches = new LinkedHashMap<>();
    private final List<List<Patch>> reused = new ArrayList<>();
    private final Map<String, String> hashes = new LinkedHashMap<>();
    private final Map<String, Issue> current = new LinkedHashMap<>();
    private final Map<Issue, String> resolved = new LinkedHashMap<>();
    private final List<Issue> outstanding = new ArrayList<>();
    private boolean complete;
    private boolean incompleteResponse;
    private int gapsResolved;

    void recordGapAnswers(int count) {
        gapsResolved = count;
    }

    public ReviewContext() {
        this(null, "");
    }

    public ReviewContext(Snapshot previous, String tests) {
        this(previous, tests, Map.of());
    }

    public ReviewContext(Snapshot previous, String tests, Map<String, Map<String, Note>> priorBatches) {
        this(previous, tests, priorBatches, null);
    }

    public ReviewContext(Snapshot previous, String tests, Map<String, Map<String, Note>> priorBatches,
                         Snapshot repositoryBaseline) {
        this(previous, tests, priorBatches, repositoryBaseline, Map.of());
    }

    public ReviewContext(Snapshot previous, String tests, Map<String, Map<String, Note>> priorBatches,
                         Snapshot repositoryBaseline, Map<String, List<String>> links) {
        this.links = Map.copyOf(links);
        this.repositoryBaseline = repositoryBaseline;
        this.previous = previous;
        this.tests = tests;
        this.priorBatches = previous == null || !tests.isEmpty() ? Map.of() : Map.copyOf(priorBatches);
    }

    Map<String, List<String>> links() {
        return links;
    }

    public Map<String, Map<String, Note>> reusableBatches() {
        return complete && tests.isEmpty() ? Map.copyOf(batches) : Map.of();
    }

    void remember(String key, Map<String, Note> notes, List<Patch> files) {
        if (ReviewBatch.reusable(notes, files)) batches.put(key, Map.copyOf(notes));
    }

    ReviewBatch reuse(String key, List<Patch> files) {
        var notes = priorBatches.get(key);
        if (notes == null || !ReviewBatch.reusable(notes, files)) return null;
        reused.add(files);
        batches.put(key, notes);
        return ReviewBatch.files(files, () -> notes);
    }

    String method(ReviewBatch batch) {
        if (batch.crossCheck()) return "Cross-component inspection";
        return reused.contains(batch.patches()) ? "Reused patch inspection" : "Patch inspection";
    }

    String fileMethod(ReviewBatch batch) {
        return reused.contains(batch.patches()) ? REUSED_FILE_CHECK : FILE_CHECK;
    }

    void begin(List<Patch> source) throws ReviewBatch.Limit {
        if (!hashes.isEmpty()) throw new IllegalStateException("Reuse requires a new review context");
        for (Patch patch : source) hashes.put(patch.file(), patch.editHash());
        if (previous == null) return;

        previous = FindingContinuity.align(previous, source, hashes);
        previous.open().stream().filter(issue -> hashes.containsKey(issue.path())).forEach(outstanding::add);
    }

    public Snapshot alignedPrevious() {
        return previous;
    }

    private boolean changed(String path) {
        return previous == null || !hashes.get(path).equals(previous.hashes().get(path));
    }

    Map<String, Issue> checks(List<Patch> files) {
        var checks = new LinkedHashMap<String, Issue>();
        for (var issue : outstanding) {
            if (files.stream().anyMatch(file -> file.file().equals(issue.path()))) {
                checks.put("R" + (checks.size() + 1), issue);
            }
        }
        return checks;
    }

    // Repository findings give context. Only PR findings require an explicit resolution.
    private List<Map<String, String>> relatedFindings(List<Patch> files) {
        if (repositoryBaseline == null) return List.of();
        var paths = new HashSet<String>();
        for (Patch file : files) {
            paths.add(file.file());
            if (!file.previousFile().isEmpty()) paths.add(file.previousFile());
        }
        return repositoryBaseline.open().stream()
                .filter(issue -> paths.contains(issue.path()))
                .map(issue -> Map.of("file", issue.path(), "criterion", issue.category(),
                        "observation", issue.note().evidence())).toList();
    }

    String input(List<Patch> files, Map<String, Issue> checks) {
        var data = new LinkedHashMap<String, Object>();
        var related = relatedFindings(files);
        if (!related.isEmpty()) data.put("baseCommitFindings", related);
        if (!tests.isEmpty()) data.put("operatorTestTotals", tests);
        if (previous != null) {
            data.put("changedFiles", files.stream().map(Patch::file).filter(this::changed).toList());
            checks.forEach((key, issue) -> data.put(key, Map.of("file", issue.path(), "category", issue.category(),
                    "cause", issue.note().cause(), "observation", issue.note().evidence())));
        }
        return data.isEmpty() ? "" : MAPPER.writeValueAsString(data) + "\n";
    }

    void recheck(Issue issue, Note answer, List<Patch> files) {
        if (answer.finding()) {
            // A newly confirmed defect can be more severe than the original suggestion.
            if (answer.rating().moreSevereThan(issue.note().rating())) {
                outstanding.remove(issue);
                outstanding.add(new Issue(issue.path(), issue.category(), new Note(answer.score(), answer.file(),
                        answer.evidence(), answer.fix(), issue.note().cause())));
            }
            return;
        }
        if (answer.rating() != ReviewScore.PASS) return;
        var citation = files.get(answer.file() - 1).file();
        if (!citation.equals(issue.path()) || !changed(citation)) return;
        resolved.put(issue, answer.evidence());
        outstanding.remove(issue);
    }

    List<Issue> outstanding() {
        return List.copyOf(outstanding);
    }

    void record(Issue issue) {
        String key = issue.category() + "\n" + issue.key();
        current.merge(key, issue, (first, second) ->
                second.note().rating().moreSevereThan(first.note().rating()) ? second : first);
    }

    boolean hasBaseline() {
        return previous != null;
    }

    boolean known(Issue issue) {
        return previous != null && previous.open().stream().anyMatch(old -> old.key().equals(issue.key()));
    }

    void markIncomplete() {
        incompleteResponse = true;
    }

    public boolean incompleteResponse() {
        return incompleteResponse;
    }

    void complete() {
        complete = true;
    }

    public Snapshot snapshot(String head) {
        return complete ? new Snapshot(head, hashes, List.copyOf(current.values())) : null;
    }

    String summary() {
        var text = new StringBuilder();
        if (repositoryBaseline != null) {
            text.append("Repository baseline · ").append(repositoryBaseline.head(), 0, 7)
                    .append(" · current diff assessed independently.\n\n");
        }
        if (!tests.isEmpty()) text.append(tests).append("\n\n");
        if (previous != null) {
            long changed = hashes.keySet().stream().filter(this::changed).count();
            text.append("Since ").append(previous.head(), 0, 7).append(" · ").append(changed)
                    .append(" new or changed text patches · ").append(hashes.size() - changed)
                    .append(" unchanged · all checked.\n\n");
            for (var old : previous.open()) {
                if (!hashes.containsKey(old.path())) {
                    text.append("No longer in text diff · ").append(old.category()).append(" · ")
                            .append(Feedback.plain(old.path())).append("\n\n");
                }
            }
            for (var entry : resolved.entrySet()) {
                var issue = entry.getKey();
                if (current.values().stream().noneMatch(open -> issue.key().equals(open.key()))) {
                    text.append("Resolved · ").append(issue.category()).append(" · ")
                            .append(Feedback.plain(issue.path())).append(" · ")
                            .append(Feedback.plain(entry.getValue())).append("\n\n");
                }
            }
        }
        if (!reused.isEmpty()) text.append("Primary batches · ").append(reused.size())
                .append(" reused · interactions reviewed again.\n\n");
        if (gapsResolved > 0) text.append("Evidence gaps answered from full patches · ").append(gapsResolved).append("\n\n");
        return text.toString();
    }
}
