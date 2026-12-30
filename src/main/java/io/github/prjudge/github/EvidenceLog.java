package io.github.prjudge.github;

import io.github.prjudge.ReviewSession;
import io.github.prjudge.ai.ReviewContext.Usage;
import io.github.prjudge.ai.ReviewContext.Evidence;
import io.github.prjudge.ai.ReviewContext.Issue;
import io.github.prjudge.ai.ReviewContext.Snapshot;
import io.github.prjudge.domain.ReviewStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** History is for inspection only. The merge gate never consumes archived verdicts. */
record EvidenceLog(List<Run> runs) {
    private static final int MAX_RUNS = 24;

    EvidenceLog {
        runs = List.copyOf(runs);
    }

    enum State { NEW, PERSISTENT, RESOLVED, REGRESSED, LEFT_SCOPE, OPEN }

    record Finding(Issue issue, State state, String explanation) {
        String id() {
            return identity(issue);
        }
    }

    record Run(long checkId, String scope, String base, String head, String policyVersion, String reviewer,
               String testKey, ReviewStore.Tests tests, String recordedAt, ReviewStatus status,
               Long durationMillis, List<Usage> usage, Map<String, String> patchHashes,
               List<Evidence> observations, List<Finding> findings, boolean complete) {
        Run {
            usage = List.copyOf(usage);
            patchHashes = Map.copyOf(patchHashes);
            observations = List.copyOf(observations);
            findings = List.copyOf(findings);
        }

        String contextHash() {
            return ReviewSession.digest(List.of(scope, head, testKey, new TreeMap<>(patchHashes)));
        }

        String summary() {
            boolean known = !usage.isEmpty() && usage.stream()
                    .allMatch(item -> item.inputTokens() > 0 && item.outputTokens() >= 0);
            String tokens = known ? usage.stream().mapToLong(Usage::inputTokens).sum() + " input · "
                    + usage.stream().mapToLong(Usage::outputTokens).sum() + " output" : "tokens unavailable";
            return "Evidence · " + observations.size() + " observations · " + durationMillis + " ms · " + tokens;
        }
    }

    private static String identity(Issue issue) {
        var note = issue.note();
        String cause = note.cause().isBlank() ? note.evidence() + "\n" + note.fix() : note.cause();
        return ReviewSession.digest(List.of(issue.path(), issue.category(), cause));
    }

    List<Finding> changes(String scope, Snapshot previous, Snapshot current, Map<Issue, String> resolutions) {
        if (current == null) return List.of();
        var prior = new HashMap<String, State>();
        for (var run : runs) {
            if (run.scope().equals(scope) && run.complete()) {
                for (var event : run.findings()) {
                    State state = event.state() == State.NEW ? State.OPEN : event.state();
                    prior.put(event.id(), state);
                }
            }
        }
        if (previous != null) previous.open().forEach(issue -> prior.put(identity(issue), State.OPEN));

        var changes = new ArrayList<Finding>();
        var open = new HashSet<String>();
        for (var issue : current.open()) {
            String id = identity(issue);
            open.add(id);
            var state = switch (prior.getOrDefault(id, State.NEW)) {
                case NEW, LEFT_SCOPE -> State.NEW;
                case RESOLVED -> State.REGRESSED;
                default -> State.PERSISTENT;
            };
            changes.add(new Finding(issue, state, ""));
        }
        if (previous != null) {
            for (var issue : previous.open()) {
                if (open.contains(identity(issue))) continue;
                if (resolutions.containsKey(issue)) {
                    changes.add(new Finding(issue, State.RESOLVED, resolutions.get(issue)));
                } else {
                    changes.add(new Finding(issue, State.LEFT_SCOPE, "Absent from this diff. Resolution unverified."));
                }
            }
        }
        return List.copyOf(changes);
    }

    EvidenceLog append(Run run) {
        var retained = new ArrayList<>(runs);
        retained.add(run);
        return new EvidenceLog(retained.subList(Math.max(0, retained.size() - MAX_RUNS), retained.size()));
    }
}
