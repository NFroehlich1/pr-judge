package io.github.prjudge.ai;

import io.github.prjudge.domain.ReviewScore;
import io.github.prjudge.ai.DiffReview.Note;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.github.prjudge.Json.MAPPER;

/** A single bounded follow-up. The model can reference the PR inventory, never a filesystem or URL. */
final class ContextCheck {
    static final String TASK = """
            Answer each G-numbered evidence gap separately using the requested full patch.
            PASS only when the requested file directly answers this exact question. Cite that file.
            If more evidence is needed, keep UNCLEAR. Do not reassess unrelated categories.
            """;
    private record Gap(Map<String, Note> rows, String category, Patch requested) {}

    private final List<Patch> source;
    private final List<Patch> files = new ArrayList<>();
    private final Map<String, Gap> gaps = new LinkedHashMap<>();

    ContextCheck(List<Patch> source, List<ReviewBatch> batches, List<Map<String, Note>> answers) {
        this.source = source;
        int bytes = 0;
        for (int index = 0; index < batches.size(); index++) {
            var rows = answers.get(index);
            for (var entry : rows.entrySet()) {
                if (ReviewBatch.fileRow(entry.getKey())) continue;
                var note = entry.getValue();
                if (note.rating() != ReviewScore.UNVERIFIED || note.fix().isBlank()) continue;
                var patch = requestedPatch(note.fix().strip());
                if (patch == null || batches.get(index).patches().contains(patch)) continue;
                if (!files.contains(patch)) {
                    if (bytes + patch.sizeBytes() > BatchPlanner.BATCH_BYTES) continue;
                    files.add(patch);
                    bytes += patch.sizeBytes();
                }
                gaps.put("G" + (gaps.size() + 1), new Gap(rows, entry.getKey(), patch));
            }
        }
    }

    private Patch requestedPatch(String path) {
        var matches = source.stream().filter(p -> p.file().equals(path) || p.file().endsWith("/" + path)).toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }

    boolean isEmpty() {
        return gaps.isEmpty();
    }

    List<Patch> files() {
        return List.copyOf(files);
    }

    List<String> ids() {
        return List.copyOf(gaps.keySet());
    }

    String questions() {
        var questions = new LinkedHashMap<String, Object>();
        gaps.forEach((id, gap) -> questions.put(id, Map.of("category", gap.category(),
                "file", gap.requested().file(), "question", gap.rows().get(gap.category()).evidence())));
        return MAPPER.writeValueAsString(questions) + "\n";
    }

    int apply(Map<String, Note> answers) {
        if (!answers.keySet().equals(gaps.keySet())) throw new IllegalArgumentException("Incomplete context check");
        int resolved = 0;
        for (var entry : gaps.entrySet()) {
            var answer = answers.get(entry.getKey());
            var gap = entry.getValue();
            if (answer.file() == 0 || !files.get(answer.file() - 1).equals(gap.requested())) continue;
            if (answer.rating() == ReviewScore.PASS || answer.finding()) {
                gap.rows().put(gap.category(), answer.atFile(source.indexOf(gap.requested()) + 1));
                resolved++;
            }
        }
        return resolved;
    }
}
