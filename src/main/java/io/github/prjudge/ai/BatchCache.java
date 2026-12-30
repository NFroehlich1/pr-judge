package io.github.prjudge.ai;

import io.github.prjudge.ai.DiffReview.Note;
import io.github.prjudge.domain.ReviewScore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reuse only complete, clean answers for a matching batch. */
final class BatchCache {
    private final Map<String, Map<String, Note>> priorBatches;
    private final Map<String, Map<String, Note>> batches = new LinkedHashMap<>();
    private final List<List<Patch>> reused = new ArrayList<>();

    BatchCache(Map<String, Map<String, Note>> priorBatches) {
        this.priorBatches = Map.copyOf(priorBatches);
    }

    Map<String, Map<String, Note>> saved() {
        return Map.copyOf(batches);
    }

    int hits() {
        return reused.size();
    }

    void remember(String key, Map<String, Note> notes) {
        if (notes.values().stream().noneMatch(Note::needsVerification)) batches.put(key, Map.copyOf(notes));
    }

    ReviewBatch reuse(String key, List<Patch> files) {
        var notes = priorBatches.get(key);
        if (notes == null) return null;
        for (Note note : notes.values()) {
            if (note.needsVerification() || note.file() > files.size()) return null;
            if (note.rating() == ReviewScore.PASS && note.file() == 0) return null;
        }
        reused.add(files);
        batches.put(key, notes);
        return ReviewBatch.files(files, () -> notes);
    }

    String method(ReviewBatch batch) {
        if (batch.crossCheck()) return "Cross-component inspection";
        return reused.contains(batch.patches()) ? "Reused patch inspection" : "Patch inspection";
    }
}
