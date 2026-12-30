package io.github.prjudge.ai;

import io.github.prjudge.ai.ReviewContext.Issue;
import io.github.prjudge.ai.ReviewContext.Snapshot;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/** Align prior findings once, before batching or exposing any data to the reviewer. */
final class FindingContinuity {
    private FindingContinuity() {}

    static Snapshot align(Snapshot previous, List<Patch> source, Map<String, String> edits)
            throws ReviewBatch.Limit {
        var priorHashes = new HashMap<>(previous.hashes());
        var issues = new ArrayList<Issue>();
        var targets = new HashSet<String>();
        var paths = new HashMap<String, String>();
        var added = source.stream().filter(file -> !priorHashes.containsKey(file.file())).toList();
        for (var issue : previous.open()) {
            String old = issue.path();
            if (edits.containsKey(old)) {
                issues.add(issue);
                continue;
            }
            if (!paths.containsKey(old)) {
                String target = locate(old, previous.hashes().get(old), added, edits);
                if (!targets.add(target)) throw ambiguous(old);
                paths.put(old, target);
                priorHashes.put(target, priorHashes.remove(old));
            }
            issues.add(new Issue(paths.get(old), issue.category(), issue.note()));
        }
        return new Snapshot(previous.head(), priorHashes, issues);
    }

    // A cumulative PR diff can show a moved addition without GitHub rename metadata.
    private static String locate(String old, String hash, List<Patch> added, Map<String, String> edits)
            throws ReviewBatch.Limit {
        if (added.isEmpty()) return old;
        var candidates = added.stream().filter(file -> old.equals(file.previousFile())
                || hash.equals(edits.get(file.file()))).toList();
        if (candidates.size() == 1) return candidates.getFirst().file();
        throw ambiguous(old);
    }

    private static ReviewBatch.Limit ambiguous(String old) {
        return new ReviewBatch.Limit("Cannot safely trace a previous finding · " + Feedback.plain(old)
                + ". Separate the move from unrelated edits.");
    }
}
