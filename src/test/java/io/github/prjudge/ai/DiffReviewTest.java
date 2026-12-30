package io.github.prjudge.ai;

import io.github.prjudge.ai.DiffReview.Note;
import io.github.prjudge.domain.ReviewPolicy;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.github.prjudge.Samples.POLICY;
import static io.github.prjudge.domain.ReviewStatus.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class DiffReviewTest {
    private static final Patch CODE = new Patch("src/App.java", "@@ -1 +1 @@\n-old\n+new");
    private static final Note SOUND = new Note("2", 1, "Covered by the change.", "");
    private final Map<String, Note> notes = new LinkedHashMap<>();
    private final DiffReview review = new DiffReview((patches, ids) -> notes);

    DiffReviewTest() {
        for (String id : POLICY.requiredRows()) notes.put(id, SOUND);
    }

    @Test
    void allCategoriesCitingOnlyOneOfTwoFilesCannotPass() throws Exception {
        var files = List.of(CODE, new Patch("Billing.java", "+return total;"));
        var result = review.review(POLICY, files);
        assertEquals(UNVERIFIED, result.status());
        assertTrue(result.summary().contains("Billing.java"));
        notes.put("F1", SOUND);
        notes.put("F2", SOUND);
        assertEquals(UNVERIFIED, review.review(POLICY, files).status());
        notes.put("F2", new Note("2", 2, "Returns the invoice total.", ""));
        assertEquals(APPROVED, review.review(POLICY, files).status());
        notes.put("F2", new Note("?", 2, "No caller provided.", ""));
        assertEquals(UNVERIFIED, review.review(POLICY, files).status());
        notes.put("F2", new Note("0", 2, "Ignores tax.", "Add tax."));
        assertEquals(FAILED, review.review(POLICY, files).status());
    }

    @Test
    void evenASingleFileNeedsAPrimaryCitation() throws Exception {
        notes.replaceAll((id, note) -> new Note("2", 0, "Generic pass.", ""));
        var gap = review.review(POLICY, List.of(CODE));
        assertEquals(UNVERIFIED, gap.status());
        assertTrue(gap.summary().contains("| Q01 | Functional Correctness | 🔵 ? |"));
    }

    @Test
    void providerIdentityIsIndependentOfTransportAndRetryPolicy() {
        var provider = new DiffReview.Model() {
            public ProviderProfile profile() {
                return new ProviderProfile("private-model/v3", ProviderProfile.Boundary.LOCAL,
                        ProviderProfile.Retry.PUBLICATION_ONLY, ProviderProfile.History.REVISION_STORE);
            }

            public Map<String, Note> inspect(List<Patch> patches, List<String> rows) {
                return notes;
            }
        };
        var custom = new DiffReview(provider);
        assertEquals("private-model/v3", custom.engine());
        assertEquals(ProviderProfile.Retry.PUBLICATION_ONLY, custom.profile().retry());
        assertNotEquals(new DiffReview(new Ollama()).engine(), custom.engine());
        assertThrows(IllegalArgumentException.class, () -> ProviderProfile.local("missing id"));
    }

    @Test
    void catalogueCoversQualityAndAllTenWebRisks() {
        assertEquals(26, Rubric.NAMES.size());
        assertTrue(Rubric.NAMES.keySet().containsAll(POLICY.requiredRows()));
        assertTrue(Rubric.instructions(true).contains("A01 Broken Access Control"));
        assertTrue(Rubric.instructions(false).contains("Q03.09 Beginner comprehension"));
        assertFalse(Rubric.instructions(false).contains("A10 Mishandling"));
    }

    @Test
    void greenMeansNoFindingAndNeverPublishesUnverifiedClaimsAboutOperations() throws Exception {
        notes.put("A09", new Note("2", 1, "All alerts were delivered.", ""));
        notes.put("A04", new Note("N/A", 0, "No cryptographic operations changed.", ""));
        var result = review.review(POLICY, List.of(CODE));
        assertEquals(APPROVED, result.status());
        assertTrue(result.summary().contains("🟢 2 No finding"));
        assertTrue(result.summary().contains("| A09 | Security Logging and Alerting Failures | 🟢 2 |"));
        assertFalse(result.summary().contains("All alerts were delivered."));
        assertTrue(result.summary().contains("No cryptographic operations changed."));
    }

    @Test
    void worstScoreWinsAndEachActionIsVisible() throws Exception {
        notes.put("Q03", new Note("1", 1, "The unit is unclear.", "Name the duration."));
        notes.put("A01", new Note("0", 1, "Ownership check missing.", "Scope lookup to the owner."));
        notes.put("Q11", new Note("?", 0, "Unbounded input.", "Measure worst case."));
        var result = review.review(POLICY, List.of(CODE));
        assertEquals(FAILED, result.status());
        assertTrue(result.title().startsWith("🔴"));
        assertTrue(result.summary().contains("🔴 A01 · Broken Access Control · src/App.java"));
        assertTrue(result.summary().contains("Name the duration."));
        assertTrue(result.summary().contains("Measure worst case."));
        assertTrue(result.summary().contains("| Q09 | Security & Privacy | 🔴 0 |"));
    }

    @Test
    void excludesUnrelatedScopeButNeverAcceptsMissingWebEvidence() throws Exception {
        notes.put("A04", new Note("N/A", 0, "No cryptographic operations changed.", ""));
        assertEquals(APPROVED, review.review(POLICY, List.of(CODE)).status());
        notes.remove("A09");
        assertEquals(UNVERIFIED, review.review(POLICY, List.of(CODE)).status());
        notes.put("A09", SOUND);
        notes.put("Q09", new Note("N/A", 0, "No security impact.", ""));
        assertEquals(UNVERIFIED, review.review(POLICY, List.of(CODE)).status());
    }

    @Test
    void sourceCannotTriggerMentionsOrAddMarkdownToFeedback() throws Exception {
        notes.put("Q03", new Note("1", 1, "See @someone\n## Fake | <img>", "[click](https://example.org)"));
        var result = review.review(POLICY, List.of(new Patch("@admin/shop.java", CODE.text())));
        for (String unsafe : List.of("@", "\n## Fake", "<img>", "https://", "[click]")) {
            assertFalse(result.summary().contains(unsafe));
        }
    }

    @Test
    void invalidReferencesAndScoresCannotBeGreen() throws Exception {
        notes.put("Q03", new Note("0", 2, "Bad guard.", "Require a valid owner."));
        assertEquals(ERROR, review.review(POLICY, List.of(CODE)).status());
        assertThrows(IllegalArgumentException.class, () -> new Note("1", 1, "Issue", ""));
        assertThrows(IllegalArgumentException.class, () -> new Note("APPROVED", 0, "Pass", ""));
        assertThrows(IllegalArgumentException.class, () -> new Note("2", 0, " ", ""));
    }

    @Test
    void missingTextAndTruncatedPatchesStayVisible() throws Exception {
        var missing = Patch.fromGitHub("Other.java", CODE.text(), 3, 1);
        var result = review.review(POLICY, List.of(CODE, missing));
        assertEquals(UNVERIFIED, result.status());
        assertTrue(result.summary().contains("Other.java"));
        assertEquals(UNVERIFIED, review.review(POLICY, List.of()).status());
        assertEquals(UNVERIFIED, review.review(POLICY, List.of(new Patch("only.png", ""))).status());
    }

    @Test
    void localDiffAndGitHubPatchHaveTheSameMeaning() throws Exception {
        String diff = "diff --git a/src/App.java b/src/App.java\n--- a/src/App.java\n+++ b/src/App.java\n"
                + CODE.text() + "\ndiff --git a/pic.png b/pic.png\nBinary files differ\n";
        var patches = Patch.readGitDiff(new ByteArrayInputStream(diff.getBytes(UTF_8)));
        assertEquals(Patch.fromGitHub("src/App.java", CODE.text(), 1, 1), patches.getFirst());
        assertEquals(CODE, patches.getFirst());
        assertTrue(review.review(POLICY, patches).summary().contains("Image excluded"));
        var tooBig = new ByteArrayInputStream(new byte[48 * 1024 + 1]);
        assertThrows(IOException.class, () -> Patch.readGitDiff(tooBig));
    }

    @Test
    void cancellationIsPropagatedWithoutApprovingPartialOutput() {
        var stopped = new DiffReview((patches, ids) -> { throw new InterruptedException(); });
        assertThrows(InterruptedException.class, () -> stopped.review(new ReviewPolicy(false, Map.of()), List.of(CODE)));
    }
}
