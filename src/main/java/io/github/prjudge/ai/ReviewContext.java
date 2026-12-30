package io.github.prjudge.ai;

import io.github.prjudge.ai.DiffReview.Note;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    public record Evidence(String criterion, String component, String method, Note result) {}

    private final List<Evidence> observations = new ArrayList<>();
    private final List<OpenAiReview.Usage> usage = new ArrayList<>();

    void observe(String criterion, String component, String method, Note result) {
        String verification = localAnswers.containsKey(criterion) ? "Local scope check" : method;
        observations.add(new Evidence(criterion, component, verification, result));
    }

    public List<Evidence> observations() {
        return List.copyOf(observations);
    }

    public Map<Issue, String> resolutions() {
        return findings.resolutions();
    }

    void generation(OpenAiReview.Usage counts) {
        usage.add(counts);
    }

    public List<OpenAiReview.Usage> usage() {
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

    final FindingTracker findings;
    final BatchCache cache;
    private final Snapshot repositoryBaseline;
    private final String tests;
    private final Map<String, Note> localAnswers = new LinkedHashMap<>();
    private boolean complete;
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
        this.repositoryBaseline = repositoryBaseline;
        this.findings = new FindingTracker(previous);
        this.tests = tests;
        this.cache = new BatchCache(previous == null || !tests.isEmpty() ? Map.of() : priorBatches);
    }

    public Map<String, Map<String, Note>> reusableBatches() {
        return complete && tests.isEmpty() ? cache.saved() : Map.of();
    }

    // Only a previously reviewed, single prose document qualifies. Code, mixed diffs,
    // examples, unknown markup and unresolved findings always get the full rubric.
    Map<String, Note> localScope(List<Patch> source, List<String> criteria) {
        Snapshot prior = alignedPrevious();
        if (prior == null || !prior.open().isEmpty() || source.size() != 1 || !tests.isEmpty()) return Map.of();
        Patch patch = source.getFirst();
        if (!prior.hashes().keySet().equals(Set.of(patch.file())) || !patch.previousFile().isEmpty()
                || !patch.file().matches("docs/[a-zA-Z0-9_/-]+\\.md")) return Map.of();
        var lines = patch.text().lines().filter(line -> !line.startsWith("@@ ")).toList();
        if (lines.stream().noneMatch(line -> line.startsWith("+") || line.startsWith("-"))) return Map.of();
        if (!lines.stream().allMatch(line -> line.matches("[-+ ][\\p{L} .,!?]*"))) return Map.of();
        var reason = new Note("N/A", 0, "Prose edit only. No algorithm or runtime workload changes.", "");
        for (String id : criteria) {
            if (id.startsWith("Q02.") || id.startsWith("Q11.")) localAnswers.put(id, reason);
        }
        return Map.copyOf(localAnswers);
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
        if (findings.hasBaseline()) {
            data.put("changedFiles", files.stream().map(Patch::file).filter(findings::changed).toList());
            checks.forEach((key, issue) -> data.put(key, Map.of("file", issue.path(), "category", issue.category(),
                    "cause", issue.note().cause(), "observation", issue.note().evidence())));
        }
        return data.isEmpty() ? "" : MAPPER.writeValueAsString(data) + "\n";
    }

    public Snapshot alignedPrevious() {
        return findings.alignedPrevious();
    }

    void complete() {
        complete = true;
    }

    public Snapshot snapshot(String head) {
        return complete ? findings.snapshot(head) : null;
    }

    String summary() {
        var text = new StringBuilder();
        if (repositoryBaseline != null) {
            text.append("Repository baseline · ").append(repositoryBaseline.head(), 0, 7)
                    .append(" · advisory context only. Current diff assessed independently.\n\n");
        }
        if (!tests.isEmpty()) text.append(tests).append("\n\n");
        findings.appendSummary(text);
        if (!localAnswers.isEmpty()) text.append(localAnswers.size())
                .append(" local scope checks · prose only · algorithm and performance criteria excluded.\n\n");
        if (cache.hits() > 0) text.append("Primary batches · ").append(cache.hits())
                .append(" reused · interactions reviewed again.\n\n");
        if (gapsResolved > 0) text.append("Evidence gaps answered from full patches · ").append(gapsResolved).append("\n\n");
        return text.toString();
    }
}
