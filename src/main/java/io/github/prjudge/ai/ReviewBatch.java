package io.github.prjudge.ai;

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
        Map<String, DiffReview.Note> run() throws IOException, InterruptedException;
    }

    static ReviewBatch files(List<Patch> patches, Request request) {
        return new ReviewBatch(patches, false, request);
    }

    // A single patch has an unambiguous citation. Larger requests need one explicit row per file.
    static List<String> primaryIds(List<String> criteria, int count) {
        if (count == 1) return criteria;
        var ids = new ArrayList<>(criteria);
        for (int file = 1; file <= count; file++) ids.add("F" + file);
        return List.copyOf(ids);
    }

    static boolean citesFile(Map<String, DiffReview.Note> notes, int count, int local, int number) {
        if (count == 1) {
            return notes.values().stream().anyMatch(note -> note.file() == number &&
                    (note.finding() || note.rating() == ReviewScore.PASS));
        }
        var note = notes.get("F" + local);
        return note != null && note.file() == number &&
                note.rating() != ReviewScore.NOT_APPLICABLE;
    }

    static boolean reusable(Map<String, DiffReview.Note> notes, int count) {
        for (var note : notes.values()) {
            if (note.needsVerification() || note.file() > count) return false;
            if (note.rating() == ReviewScore.PASS && note.file() == 0) return false;
        }
        for (int file = 1; file <= count; file++) {
            if (!citesFile(notes, count, file, file)) return false;
        }
        return true;
    }

    Map<String, DiffReview.Note> globalReferences(Map<String, DiffReview.Note> notes, List<String> paths) {
        var numbered = new LinkedHashMap<String, DiffReview.Note>();
        notes.forEach((id, note) -> {
            int file = note.file() == 0 ? 0 : paths.indexOf(patches.get(note.file() - 1).file()) + 1;
            numbered.put(id, note.atFile(file));
        });
        return numbered;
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
