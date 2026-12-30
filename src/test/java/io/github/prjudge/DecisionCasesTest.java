package io.github.prjudge;

import io.github.prjudge.domain.*;
import io.github.prjudge.domain.ReviewReport.*;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

import static io.github.prjudge.Json.MAPPER;
import static io.github.prjudge.Samples.*;
import static io.github.prjudge.domain.ReviewStatus.*;
import static org.junit.jupiter.api.Assertions.*;

class DecisionCasesTest {
    @TestFactory
    Stream<DynamicTest> contract() throws Exception {
        var spec = MAPPER.readTree(Files.readString(Path.of("spec/decision-cases.json")));
        var cases = spec.path("cases");
        assertEquals(39, cases.size());
        return cases.valueStream().map(test -> DynamicTest.dynamicTest(test.path("name").asString(), () -> {
            var input = (ObjectNode) spec.path("baseline").deepCopy();
            merge(input, (ObjectNode) test.path("patch"));
            ReviewStatus result = run(input);
            String expected = test.path("expected").asString();
            assertEquals(expected, result.name());
            assertEquals(expected.equals("APPROVED"), result.allowsMerge());
            assertEquals(expected.equals("APPROVED"), result.exitCode() == 0);
        }));
    }

    // Fixture defaults and shortcuts never enter the production report parser.
    private ReviewStatus run(JsonNode input) {
        var active = new Attempt(input.path("activeKey").asString(), input.path("activeAttempt").asLong());
        var run = new Attempt(input.path("runKey").asString(), input.path("runAttempt").asLong());
        var outcomes = new ArrayList<Decision>();
        var planned = input.path("plannedChanges").valueStream().map(JsonNode::asString).toList();
        var reported = input.path("changes");
        for (String id : reported.propertyNames()) {
            if (!planned.contains(id)) return ERROR;
            var change = reported.path(id);
            boolean web = change.path("web").asBoolean(false);
            var policy = new ReviewPolicy(web, Map.of());
            var plan = new ReviewPlan(41, 7, BASE, HEAD, List.of(id), policy);
            var rows = passingRows(web);
            var exclusions = change.path("approvedExclusions");
            apply(rows, change.path("scores"), exclusions);
            apply(rows, change.path("risks"), exclusions);
            List<String> citations = plan.files();
            if (input.has("citedFiles")) {
                citations = input.path("citedFiles").valueStream().map(JsonNode::asString).filter(id::equals).toList();
            }
            var report = new ReviewReport("test", List.of(new Change(citations, rows)), Map.of());
            try {
                outcomes.add(new ReviewJudge().evaluate(plan, "test", report));
            } catch (IllegalArgumentException invalid) {
                outcomes.add(Decision.stop(ERROR, "Invalid observation"));
            }
        }

        if (!input.path("allFilesCovered").asBoolean() || reported.size() < planned.size()) {
            outcomes.add(Decision.stop(UNVERIFIED, "Incomplete plan coverage"));
        }
        if (input.path("openImprovement").asBoolean()) {
            outcomes.add(Decision.stop(CHANGES_REQUIRED, "Open improvement"));
        }
        return run.resolve(active, input.path("phase").asString(), Decision.combine(outcomes).status());
    }

    private void apply(Map<String, Observation> rows, JsonNode scores, JsonNode exclusions) {
        for (String id : scores.propertyNames()) {
            String score = scores.path(id).asString();
            if (score.equals("missing")) {
                rows.remove(id);
                continue;
            }
            String proof = score.equals("N/A") ? exclusions.path(id).asString("") : "Synthetic observation";
            rows.put(id, new Observation(score, proof, "Synthetic challenge"));
        }
    }

    private void merge(ObjectNode target, ObjectNode patch) {
        for (String field : patch.propertyNames()) {
            var value = patch.path(field);
            if (value.isNull()) target.remove(field);
            else if (value instanceof ObjectNode nested && target.path(field) instanceof ObjectNode original) {
                merge(original, nested);
            } else target.set(field, value.deepCopy());
        }
    }
}
