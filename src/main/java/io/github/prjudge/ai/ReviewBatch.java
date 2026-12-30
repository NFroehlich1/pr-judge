package io.github.prjudge.ai;

import io.github.prjudge.ai.DiffReview.Note;
import io.github.prjudge.domain.ReviewJudge;
import io.github.prjudge.domain.ReviewScore;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A preflighted request with its own one-based file numbering. */
public record ReviewBatch(List<Patch> patches, boolean crossCheck, Request request) {
    public ReviewBatch {
        patches = List.copyOf(patches);
        if (patches.isEmpty()) throw new IllegalArgumentException("Empty review batch");
    }

    @FunctionalInterface
    public interface Request {
        Map<String, Note> run() throws IOException, InterruptedException;
    }

    static ReviewBatch files(List<Patch> patches, Request request) {
        return new ReviewBatch(patches, false, request);
    }

    // A single patch has an unambiguous citation. Larger requests need one explicit row per file.
    static List<String> primaryIds(List<String> criteria, List<Patch> patches) {
        if (patches.size() == 1) return criteria;
        var ids = new ArrayList<>(criteria);
        for (int file = 1; file <= patches.size(); file++) {
            ids.add("F" + file);
            if (ReviewJudge.isDependencyFile(patches.get(file - 1).file())) ids.add("D" + file);
        }
        return List.copyOf(ids);
    }

    static boolean fileRow(String id) {
        return id.startsWith("F") || id.startsWith("D");
    }

    static int target(String id) {
        return Integer.parseInt(id.substring(1));
    }

    static boolean citesFile(Map<String, Note> notes, int count, int local, int number) {
        if (count == 1) {
            return notes.values().stream().anyMatch(note -> note.file() == number &&
                    (note.finding() || note.rating() == ReviewScore.PASS));
        }
        var note = notes.get("F" + local);
        return note != null && note.file() == number &&
                note.rating() != ReviewScore.NOT_APPLICABLE;
    }

    static boolean reusable(Map<String, Note> notes, List<Patch> files) {
        int count = files.size();
        for (var entry : notes.entrySet()) {
            var note = entry.getValue();
            if (note.needsVerification() || note.file() > count) return false;
            if (note.rating() == ReviewScore.PASS && note.file() == 0) return false;
            if (fileRow(entry.getKey()) && (note.file() != target(entry.getKey())
                    || note.rating() != ReviewScore.PASS)) return false;
        }
        for (int file = 1; file <= count; file++) {
            if (!citesFile(notes, count, file, file)) return false;
        }
        if (files.stream().anyMatch(file -> ReviewJudge.isDependencyFile(file.file()))) {
            boolean comparison = notes.entrySet().stream().anyMatch(entry ->
                    entry.getKey().startsWith("Q15") && entry.getValue().rating() == ReviewScore.PASS);
            if (!comparison) return false;
        }
        return notes.keySet().containsAll(primaryIds(List.of(), files));
    }

    // Validate local IDs before changing numbering. A missing row is a gap, never a reason
    // to discard the valid findings of this or another batch.
    Map<String, Note> globalReferences(Map<String, Note> notes, List<String> required, List<String> paths,
                                       int batchNumber, ReviewContext context) {
        if (!Set.copyOf(required).containsAll(notes.keySet())) {
            throw new IllegalArgumentException("Unexpected review row");
        }
        var numbered = new LinkedHashMap<String, Note>();
        for (String id : required) {
            var note = notes.get(id);
            if (note == null) {
                context.markIncomplete();
                int expected = fileRow(id) ? target(id) : 0;
                note = new Note("?", expected, "Missing " + id + " in review batch " + batchNumber + ".", "");
            } else if (fileRow(id) && (note.file() != target(id) || note.rating() == ReviewScore.NOT_APPLICABLE)) {
                context.markIncomplete();
                note = conflict(id, note);
            }
            if (note.file() > patches.size()) throw new IllegalArgumentException("Unknown batch file");
            int file = note.file() == 0 ? 0 : paths.indexOf(patches.get(note.file() - 1).file()) + 1;
            numbered.put(id, note.atFile(file));
        }
        return numbered;
    }

    private static Note conflict(String id, Note note) {
        String reason = "Conflicting file reference in " + id + ".";
        if (!note.finding()) return new Note("?", target(id), reason, "Review this file directly.");
        // Preserve the blocker against the row's assigned file. Editing the cited neighbor
        // must never resolve it. Keep the conflict explicit in the next revision's prompt.
        String evidence = reason + " " + note.evidence();
        if (evidence.length() > 512) evidence = reason;
        return new Note(note.score(), target(id), evidence, note.fix(), note.cause());
    }

    // An excerpt must never substitute for the complete patch of a missing file.
    static boolean covers(List<Patch> source, List<ReviewBatch> batches) {
        var remaining = new HashSet<>(source);
        int interactions = 0;
        for (var batch : batches) {
            if (batch.crossCheck()) {
                interactions++;
                var files = batch.patches().stream().map(Patch::file).toList();
                var expected = source.stream().map(Patch::file).toList();
                if (files.size() != expected.size() || !Set.copyOf(files).equals(Set.copyOf(expected))) return false;
            } else {
                for (var patch : batch.patches()) {
                    if (!remaining.remove(patch)) return false;
                }
            }
        }
        int expectedChecks = batches.size() > 1 ? 1 : 0;
        return remaining.isEmpty() && interactions == expectedChecks;
    }

    static final class Limit extends IOException {
        Limit(String message) {
            super(message);
        }
    }
}
