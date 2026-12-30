package io.github.prjudge.ai;

import io.github.prjudge.domain.ReviewScore;
import io.github.prjudge.domain.Decision;
import io.github.prjudge.domain.ReviewStatus;
import io.github.prjudge.domain.DiffAssessment;
import io.github.prjudge.domain.ReviewReport.Observation;
import io.github.prjudge.ai.DiffReview.Note;
import io.github.prjudge.ai.ReviewContext.Issue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class Feedback {
    private final List<String> paths;
    private final DiffAssessment assessment;
    private final Map<String, Set<Note>> findings = new LinkedHashMap<>();
    private int fileBatches;
    private boolean checkedInteractions;

    Feedback(List<Patch> source, DiffAssessment assessment) {
        this.assessment = assessment;
        this.paths = source.stream().map(Patch::file).toList();
    }

    List<String> paths() {
        return paths;
    }

    void addBatch(ReviewBatch batch, Map<String, Note> notes, ReviewContext context) {
        if (batch.crossCheck()) checkedInteractions = true;
        else fileBatches++;
        var files = batch.patches().stream().map(Patch::file).toList();
        var observations = new LinkedHashMap<String, Observation>();
        var compared = new LinkedHashSet<String>();
        String method = context.method(batch);
        notes.forEach((id, note) -> {
            boolean fileRow = ReviewBatch.fileRow(id);
            String criterion = id;
            if (fileRow) criterion = id.startsWith("D") ? "Q15" : "Q01";
            String component = note.file() == 0 ? "" : paths.get(note.file() - 1);
            boolean singleComparison = files.size() == 1 && id.startsWith("Q15") && files.getFirst().equals(component);
            if ((id.startsWith("D") || singleComparison) && (note.rating() == ReviewScore.PASS || note.finding())) {
                compared.add(component);
            }
            context.observe(criterion, component, fileRow ? context.fileMethod(batch) : method, note);
            // Per-file passes establish coverage only. They cannot waive a required category.
            if (!fileRow || note.needsVerification()) record(criterion, note, observations, context);
        });
        if (batch.crossCheck()) {
            assessment.interactions(observations);
            return;
        }
        var cited = new LinkedHashSet<String>();
        for (int index = 0; index < files.size(); index++) {
            String path = files.get(index);
            int number = paths.indexOf(path) + 1;
            if (ReviewBatch.citesFile(notes, files.size(), index + 1, number)) {
                cited.add(path);
            } else {
                var gap = new Note("?", number, "Missing primary file evidence.", "Review this file directly.");
                context.observe("Q01", path, ReviewContext.FILE_CHECK, gap);
                record("Q01", gap, observations, context);
            }
        }
        for (var issue : context.outstanding()) {
            if (files.contains(issue.path())) {
                var prior = issue.note().atFile(paths.indexOf(issue.path()) + 1);
                context.observe(issue.category(), issue.path(), "Unresolved finding", prior);
                record(issue.category(), prior, observations, context);
            }
        }
        assessment.primary(files, cited, observations, compared);
    }

    Decision decide() {
        return assessment.decide(paths);
    }

    private void record(String id, Note note, Map<String, Observation> observations, ReviewContext context) {
        String category = Rubric.category(id);
        if (note.needsVerification()) {
            findings.computeIfAbsent(id, key -> new LinkedHashSet<>()).add(note);
        }
        if (note.finding()) context.record(issue(id, note));
        var prior = observations.get(category);
        if (prior == null || note.rating().moreSevereThan(ReviewScore.fromCode(prior.score()))) {
            observations.put(category, new Observation(note.score(), note.evidence(), ""));
        }
    }

    private Issue issue(String id, Note note) {
        return new Issue(note.file() == 0 ? "" : paths.get(note.file() - 1), id, note);
    }

    String render(Decision decision, List<String> ids, List<Patch> patches, ReviewContext context) {
        var text = new StringBuilder("AI review of ").append(paths.size())
                .append(paths.size() == 1 ? " text patch" : " text patches")
                .append(" · Static review. The judge did not run tests or deploy code.\n\n");
        var criteria = context.observations().stream().map(ReviewContext.Evidence::criterion)
                .filter(id -> id.contains(".") || id.startsWith("A")).distinct().toList();
        if (criteria.stream().anyMatch(id -> id.contains("."))) {
            text.append("Review criteria · ").append(criteria.size()).append(" distinct checks across primary batches.\n\n");
        }
        text.append(context.summary());
        if (checkedInteractions) {
            text.append(fileBatches).append(" patch batches · 1 cross-component check using excerpts · ")
                    .append("worst score per category.\n\n");
        }
        for (Patch patch : patches) {
            if (patch.image()) text.append("⚪ Image excluded · ").append(plain(patch.file())).append("\n\n");
        }
        var groups = new LinkedHashMap<String, List<Issue>>();
        for (ReviewScore level : List.of(ReviewScore.DEFECT, ReviewScore.IMPROVEMENT, ReviewScore.UNVERIFIED)) {
            for (String id : findings.keySet()) {
                for (Note note : findings.get(id)) {
                    if (level != note.rating()) continue;
                    var issue = issue(id, note);
                    String key = note.finding() ? issue.key() : id + "\n" + issue.key();
                    groups.computeIfAbsent(key, unused -> new ArrayList<>()).add(issue);
                }
            }
        }
        for (var group : groups.values()) appendFinding(text, group, context);
        if (decision.status() == ReviewStatus.UNVERIFIED) {
            for (String reason : decision.reasons()) text.append("🔵 ").append(plain(reason)).append("\n\n");
        }
        return appendScorecard(text, ids);
    }

    String compactBaseline(List<String> ids) {
        var text = new StringBuilder("Complete findings and observations are in the private baseline JSON report.\n\n");
        return appendScorecard(text, ids);
    }

    private String appendScorecard(StringBuilder text, List<String> ids) {
        text.append("### Scorecard\n\n")
                .append("🟢 2 No finding · 🟡 1 Improvement · 🔴 0 Defect · 🔵 ? Missing evidence · ⚪ N/A Out of scope\n\n")
                .append("| ID | Category | Score |\n| --- | --- | --- |\n");
        for (String id : ids) {
            var note = scorecardRow(id);
            var rating = ReviewScore.fromCode(note.score());
            text.append("| ").append(id).append(" | ").append(Rubric.NAMES.get(id));
            if (rating == ReviewScore.NOT_APPLICABLE) text.append(" · ").append(plain(note.evidence()));
            text.append(" | ").append(light(rating)).append(" ").append(note.score()).append(" |\n");
        }
        return text.toString();
    }

    private void appendFinding(StringBuilder text, List<Issue> group, ReviewContext context) {
        var first = group.getFirst();
        var id = first.category();
        var note = first.note();
        text.append("### ").append(light(note.rating())).append(" ").append(id).append(" · ").append(ReviewContext.categoryNames().get(id));
        if (note.file() > 0) text.append(" · ").append(plain(paths.get(note.file() - 1)));
        if (context.known(first)) text.append(" · Still open");
        else if (note.finding() && context.hasBaseline()) text.append(" · Newly reported");
        text.append("\n\n");
        var seen = new LinkedHashSet<String>();
        var fixes = new LinkedHashSet<String>();
        for (Issue item : group) {
            if (seen.add(item.category() + item.note().evidence())) {
                if (group.size() > 1) text.append(item.category()).append(" · ");
                text.append(plain(item.note().evidence())).append("\n\n");
            }
            if (!item.note().fix().isBlank()) fixes.add(plain(item.note().fix()));
        }
        if (!fixes.isEmpty()) text.append("**Next step**  \n").append(String.join(" ", fixes)).append("\n\n");
    }

    private Observation scorecardRow(String id) {
        var row = assessment.score(id);
        if (!id.equals("Q09")) return row;
        for (String risk : Rubric.NAMES.keySet()) {
            if (!risk.startsWith("A")) continue;
            var entry = assessment.score(risk);
            if (entry != null && ReviewScore.fromCode(entry.score()).moreSevereThan(ReviewScore.fromCode(row.score()))) {
                row = entry;
            }
        }
        return row;
    }

    private static String light(ReviewScore score) {
        return switch (score) {
            case DEFECT -> "🔴";
            case IMPROVEMENT -> "🟡";
            case PASS, EXCELLENT -> "🟢";
            case NOT_APPLICABLE -> "⚪";
            case UNVERIFIED -> "🔵";
        };
    }

    // Both model output and paths can contain Markdown, mentions or control characters.
    static String plain(String value) {
        return value.replaceAll("[\\p{Cc}\\p{Cf}]", " ").replaceAll("\\s+", " ").strip()
                .replaceAll("(?i)\\b(?:https?://|www\\.)\\S+", "[link omitted]")
                .replace("@", "＠").replace("<", "‹").replace(">", "›").replace("|", "¦")
                .replaceAll("([\\\\*_~\\x60\\[\\]#])", "\\\\$1");
    }
}
