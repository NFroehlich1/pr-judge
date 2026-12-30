package io.github.prjudge.ai;

import io.github.prjudge.ai.DiffReview.Note;
import io.github.prjudge.ai.ReviewContext.Issue;
import io.github.prjudge.ai.ReviewContext.Snapshot;
import io.github.prjudge.domain.ReviewScore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Follow a cause across revisions without treating a fresh model pass as proof by itself. */
final class FindingTracker {
    private Snapshot previous;
    private final Map<String, String> hashes = new LinkedHashMap<>();
    private final Map<String, Issue> current = new LinkedHashMap<>();
    private final Map<Issue, String> resolved = new LinkedHashMap<>();
    private final List<Issue> outstanding = new ArrayList<>();

    FindingTracker(Snapshot previous) {
        this.previous = previous;
    }

    Snapshot snapshot(String head) {
        return new Snapshot(head, hashes, List.copyOf(current.values()));
    }

    Map<Issue, String> resolutions() {
        return Map.copyOf(resolved);
    }

    void begin(List<Patch> source) throws ReviewBatch.Limit {
        if (!hashes.isEmpty()) throw new IllegalStateException("Reuse requires a new review context");
        for (Patch patch : source) hashes.put(patch.file(), patch.editHash());
        if (previous == null) return;

        previous = FindingContinuity.align(previous, source, hashes);
        previous.open().stream().filter(issue -> hashes.containsKey(issue.path())).forEach(outstanding::add);
    }

    Snapshot alignedPrevious() {
        return previous;
    }

    boolean changed(String path) {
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
        Patch citation = files.get(answer.file() - 1);
        if (!changed(citation.file())) return;
        boolean direct = citation.file().equals(issue.path());
        boolean presentation = issue.category().startsWith("Q03") || issue.category().startsWith("Q16");
        if (!presentation && !citation.hasBehaviorChange(previous.hashes().get(citation.file()))) return;
        if (!direct && !confirmsDependency(issue, answer, citation, files)) return;
        String proof = direct ? answer.evidence() : citation.file() + " · " + answer.evidence();
        resolved.put(issue, proof);
        outstanding.remove(issue);
    }

    // Require the original cause, caller, a unique same-package target and a named call.
    // A reference inferred from a file name alone cannot close a finding.
    private boolean confirmsDependency(Issue issue, Note answer, Patch target, List<Patch> files) {
        if (!issue.path().endsWith(".java") || !target.file().endsWith(".java")) return false;
        if (answer.cause().isBlank() || !answer.cause().equals(issue.note().cause())) return false;
        String directory = issue.path().substring(0, issue.path().lastIndexOf('/') + 1);
        if (!target.file().startsWith(directory)) return false;
        String name = target.file().substring(directory.length());
        String type = name.substring(0, name.length() - ".java".length());
        if (!type.matches("[A-Z][a-zA-Z0-9_]*")) return false;
        var caller = files.stream().filter(file -> file.file().equals(issue.path())).findFirst();
        if (caller.isEmpty()) return false;
        var call = Pattern.compile("\\b" + type + "\\.\\w+(?=\\s*\\()");
        return caller.get().text().lines().filter(line -> line.startsWith("+") || line.startsWith(" "))
                .map(line -> line.substring(1).stripLeading())
                .filter(line -> !line.contains("//") && !line.contains("/*") && !line.startsWith("*")
                        && !line.contains("\""))
                .flatMap(line -> call.matcher(line).results())
                .map(match -> match.group())
                .anyMatch(symbol -> namesCall(answer, symbol) && namesCall(issue.note(), symbol)
                        && changesMethod(target, symbol.substring(type.length() + 1)));
    }

    private static boolean namesCall(Note note, String symbol) {
        return Pattern.compile("\\b" + Pattern.quote(symbol) + "\\b").matcher(note.evidence()).find();
    }

    // A different method in the same class is insufficient evidence. Require the
    // declaration and a changed line in its body in the same complete patch.
    private static boolean changesMethod(Patch patch, String method) {
        var declaration = Pattern.compile("^(?:(?:public|protected|private|static|final|synchronized)\\s+)*"
                + "[\\w.<>\\[\\]]+\\s+" + Pattern.quote(method) + "\\s*\\([^)]*\\)\\s*\\{.*");
        boolean inside = false;
        for (String line : patch.text().lines().toList()) {
            if (line.startsWith("@@")) inside = false;
            if (!line.startsWith("+") && !line.startsWith(" ")) continue;
            String code = line.substring(1).strip();
            if (declaration.matcher(code).matches()) inside = true;
            if (!inside || code.isEmpty() || code.startsWith("//") || code.startsWith("/*") || code.startsWith("*")) continue;
            if (line.startsWith("+") && !code.equals("}")) return true;
            if (code.contains("}")) inside = false;
        }
        return false;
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

    void appendSummary(StringBuilder text) {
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
    }
}
