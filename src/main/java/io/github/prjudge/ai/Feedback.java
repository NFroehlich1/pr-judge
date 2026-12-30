package io.github.prjudge.ai;

import io.github.prjudge.domain.ReviewJudge;
import io.github.prjudge.domain.ReviewPolicy;
import io.github.prjudge.domain.ReviewScore;
import io.github.prjudge.domain.Decision;
import io.github.prjudge.domain.ReviewStatus;
import io.github.prjudge.domain.ReviewReport.Change;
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
    private final Map<String, Note> worst = new LinkedHashMap<>();
    private final Map<String, Set<Note>> findings = new LinkedHashMap<>();
    private int fileBatches;
    private boolean checkedInteractions;

    Feedback(List<Patch> source) {
        this.paths = source.stream().map(Patch::file).toList();
    }

    List<String> paths() {
        return paths;
    }

    Change addBatch(ReviewBatch batch, Map<String, Note> notes, ReviewContext context, ReviewPolicy policy) {
        if (batch.crossCheck()) checkedInteractions = true;
        else fileBatches++;
        var files = batch.patches().stream().map(Patch::file).toList();
        var observations = new LinkedHashMap<String, Observation>();
        String method = context.cache.method(batch);
        notes.forEach((id, note) -> {
            String component = note.file() == 0 ? "" : paths.get(note.file() - 1);
            context.observe(id, component, method, note);
            record(id, note, observations, context);
        });
        if (!batch.crossCheck()) {
            for (var issue : context.findings.outstanding()) {
                if (files.contains(issue.path())) {
                    var prior = issue.note().atFile(paths.indexOf(issue.path()) + 1);
                    context.observe(issue.category(), issue.path(), "Unresolved finding", prior);
                    record(issue.category(), prior, observations, context);
                }
            }
        }
        // A required exclusion in any batch remains a gap even if another batch passed.
        observations.forEach((id, row) -> {
            if (ReviewScore.fromCode(row.score()) != ReviewScore.NOT_APPLICABLE) return;
            String reason = ReviewJudge.requiredEvidence(policy, id, files);
            if (reason.isEmpty()) return;
            var gap = new Note("?", 0, id + " " + reason, "");
            worst.merge(id, gap, Feedback::moreSevere);
            findings.computeIfAbsent(id, key -> new LinkedHashSet<>()).add(gap);
        });
        return new Change(files, observations);
    }

    private void record(String id, Note note, Map<String, Observation> observations, ReviewContext context) {
        String category = Rubric.category(id);
        worst.merge(category, note, Feedback::moreSevere);
        if (note.needsVerification()) {
            findings.computeIfAbsent(id, key -> new LinkedHashSet<>()).add(note);
        }
        if (note.finding()) context.findings.record(issue(id, note));
        var prior = observations.get(category);
        if (prior == null || note.rating().moreSevereThan(ReviewScore.fromCode(prior.score()))) {
            observations.put(category, new Observation(note.score(), note.evidence(), ""));
        }
    }

    private Issue issue(String id, Note note) {
        return new Issue(note.file() == 0 ? "" : paths.get(note.file() - 1), id, note);
    }

    private static Note moreSevere(Note first, Note second) {
        return second.rating().moreSevereThan(first.rating()) ? second : first;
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
        if (decision.status() == ReviewStatus.UNVERIFIED && groups.isEmpty()) {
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
            text.append("| ").append(id).append(" | ").append(Rubric.NAMES.get(id));
            if (note.rating() == ReviewScore.NOT_APPLICABLE) text.append(" · ").append(plain(note.evidence()));
            text.append(" | ").append(light(note.rating())).append(" ").append(note.score()).append(" |\n");
        }
        return text.toString();
    }

    private void appendFinding(StringBuilder text, List<Issue> group, ReviewContext context) {
        var first = group.getFirst();
        var id = first.category();
        var note = first.note();
        text.append("### ").append(light(note.rating())).append(" ").append(id).append(" · ").append(ReviewContext.categoryNames().get(id));
        if (note.file() > 0) text.append(" · ").append(plain(paths.get(note.file() - 1)));
        if (context.findings.known(first)) text.append(" · Still open");
        else if (note.finding() && context.findings.hasBaseline()) text.append(" · Newly reported");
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

    private Note scorecardRow(String id) {
        Note row = worst.get(id);
        if (!id.equals("Q09")) return row;
        for (var entry : worst.entrySet()) {
            if (entry.getKey().startsWith("A")) row = moreSevere(row, entry.getValue());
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
