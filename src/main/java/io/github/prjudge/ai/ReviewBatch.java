package io.github.prjudge.ai;

import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.Map;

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
