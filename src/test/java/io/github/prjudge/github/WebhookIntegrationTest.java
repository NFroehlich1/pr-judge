package io.github.prjudge.github;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.prjudge.ai.DiffReview;
import io.github.prjudge.ai.OpenAiReview;
import io.github.prjudge.ai.ProviderProfile;
import io.github.prjudge.ai.DiffReview.Note;
import io.github.prjudge.ai.Patch;
import io.github.prjudge.ai.ReviewContext;
import io.github.prjudge.domain.ReviewPlan;
import io.github.prjudge.domain.ReviewPolicy;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

import static io.github.prjudge.Json.MAPPER;
import static io.github.prjudge.Samples.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class WebhookIntegrationTest {
    private static final byte[] SECRET = "local-test-secret".repeat(3).getBytes(UTF_8);
    private static final String INSTALLATION_TOKEN = "test-installation-token";
    private static final String PR = "/repos/team/device/pulls/7";
    private static final String CHECKS = "/repos/team/device/check-runs";
    private final HttpClient client = HttpClient.newHttpClient();
    private final BlockingQueue<JsonNode> checks = new LinkedBlockingQueue<>();
    private final Queue<Throwable> failures = new ConcurrentLinkedQueue<>();
    private final InetSocketAddress local = new InetSocketAddress("127.0.0.1", 0);
    private volatile boolean moveDuringLookup;
    private volatile int emptyLookups;
    private volatile int checkLookups;
    private volatile int starts;
    private int analyses;
    private boolean offline;
    private volatile boolean rejectPublication;
    private final DiffReview.Model localModel = (patches, ids) -> {
        analyses++;
        if (offline) throw new IOException("Ollama down");
        assertEquals(1, patches.size());
        assertEquals("src/App.java", patches.getFirst().file());
        assertTrue(patches.getFirst().text().contains("+int x"));
        var notes = new LinkedHashMap<String, Note>();
        for (String id : ids) notes.put(id, new Note("2", 1, "Checked synthetic patch.", ""));
        notes.put("Q03", new Note("1", 1, "x hides the unit.", "Rename x to timeoutMillis."));
        return notes;
    };
    private final DiffReview review = new DiffReview(localModel);
    private final DiffReview externalReview = new DiffReview(new DiffReview.Model() {
        public ProviderProfile profile() { return OpenAiReview.PROFILE; }

        public Map<String, Note> inspect(List<Patch> files, List<String> ids)
                throws IOException, InterruptedException {
            return localModel.inspect(files, ids);
        }
    });
    private String baseCommit = BASE;
    private volatile String baseVisibility = "public";
    private volatile String headVisibility = "public";
    private volatile boolean draft;
    private volatile boolean moveHead;
    private volatile boolean incomplete;
    private volatile boolean secondRepository;
    private volatile int reads;
    private PublicKey publicKey;
    private HttpServer github;
    private WebhookServer bot;
    private GitHubEvents events;
    private Path inbox;
    private GitHubApi apiClient;
    private volatile JsonNode lastPublished;
    private String checkIdentity;

    @BeforeEach
    void start(@TempDir Path folder) throws Exception {
        var keys = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        publicKey = keys.getPublic();
        Path pem = folder.resolve("private.pem");
        Files.writeString(pem, Base64.getEncoder().encodeToString(keys.getPrivate().getEncoded()));
        var credentials = new AppCredentials("test-app", pem);

        github = HttpServer.create(local, 16);
        github.createContext("/", this::respond);
        github.start();
        URI api = URI.create("http://127.0.0.1:" + github.getAddress().getPort());
        apiClient = new GitHubApi(api, credentials);
        events = new GitHubEvents(apiClient, Map.of("41", POLICY), review);
        inbox = folder;
        bot = new WebhookServer(local, SECRET, events, inbox);
        bot.start();
    }

    @AfterEach
    void stop() {
        if (bot != null) bot.close();
        if (github != null) github.stop(0);
        if (!failures.isEmpty()) fail(failures.peek());
    }

    @Test
    void draftIsReviewedImmediatelyAndUnchangedDiffDoesNotRunTheModelAgain() throws Exception {
        draft = true;
        var target = new PullRequestPoller.Target(19, 41, "team/device", POLICY);
        var poller = new PullRequestPoller(51, List.of(target));
        poller.poll(apiClient, review);
        var output = nextResult("failure", "🟡 Improvements suggested").path("output");
        assertTrue(output.path("summary").asString().contains("Q03 · Human Readability · src/App.java"));
        assertTrue(output.path("summary").asString().contains("Rename x to timeoutMillis."));
        assertTrue(output.path("summary").asString().contains("A10"));
        assertFalse(output.has("text"));
        draft = false;
        poller.poll(apiClient, review);
        assertEquals(1, analyses);
        assertTrue(checks.isEmpty());
    }

    @Test
    void matchingRepositoryScanAddsContextWithoutApprovingTheDiff(@TempDir Path folder) throws Exception {
        Path checkout = committedRepository(folder, "file.py", "value = 1");
        baseCommit = git(checkout, "rev-parse", "HEAD");
        var poller = new PullRequestPoller(51, List.of(new PullRequestPoller.Target(19, 41, "team/device", POLICY)));
        poller.poll(apiClient, externalReview, folder);
        var initial = nextResult("failure", "🟡 Improvements suggested");
        assertFalse(initial.at("/output/summary").asString().contains("Repository baseline"));

        assertTrue(BaselineScan.scan(checkout, folder, passingRepositoryReviewer()).status().allowsMerge());
        poller.poll(apiClient, externalReview, folder);
        var checked = nextResult("failure", "🟡 Improvements suggested");
        String summary = checked.at("/output/summary").asString();
        assertTrue(summary.contains("Repository baseline · " + baseCommit.substring(0, 7)));
        assertTrue(summary.contains("Still open"));
        poller.poll(apiClient, externalReview, folder);
        assertEquals(2, analyses);
        assertTrue(checks.isEmpty());
        assertEquals("", new ReviewStore(folder, PLAN, externalReview.engine()).evidenceKey());
    }

    private DiffReview passingRepositoryReviewer() {
        return new DiffReview(new DiffReview.Model() {
            public ProviderProfile profile() { return OpenAiReview.PROFILE; }

            public List<String> primaryRows(List<String> categories) {
                return ReviewContext.categoryNames().keySet().stream()
                        .filter(id -> id.contains(".") || id.startsWith("A")).toList();
            }

            public Map<String, Note> inspect(List<Patch> files, List<String> categories) {
                var result = new LinkedHashMap<String, Note>();
                for (String id : primaryRows(categories)) {
                    result.put(id, new Note("2", 1, "Checked synthetic snapshot.", ""));
                }
                return result;
            }
        });
    }

    @Test
    void operatorEvidenceIsRevisionBoundAndCannotTurnAnAiFailureGreen(@TempDir Path folder) throws Exception {
        var poller = new PullRequestPoller(51, List.of(new PullRequestPoller.Target(19, 41, "team/device", POLICY)));
        var evidence = folder.resolve("tests-41-7.json");
        Files.write(evidence, MAPPER.writeValueAsBytes(new ReviewStore.Tests(HEAD, BASE, 50, 1, 0)));
        poller.poll(apiClient, externalReview, folder);
        assertTrue(nextResult("failure", "🔴 Defect found").at("/output/summary").asString().contains("1 failed"));
        assertEquals(0, analyses);
        Files.write(evidence, MAPPER.writeValueAsBytes(new ReviewStore.Tests(HEAD, BASE, 51, 0, 0)));
        poller.poll(apiClient, externalReview, folder);
        var output = nextResult("failure", "🟡 Improvements suggested").at("/output/summary").asString();
        assertTrue(output.contains("51 passed"));
        poller.poll(apiClient, externalReview, folder);
        assertEquals(1, analyses);
        var history = Files.readString(folder.resolve("state-41-7.json"));
        assertFalse(history.contains("+int x"));
        assertFalse(history.contains(INSTALLATION_TOKEN));
        var report = new ReviewStore(folder, PLAN, externalReview.engine());
        assertEquals(new ReviewStore.Lookups(1, 2), report.lookups());
        var archive = report.archive();
        assertEquals(2, archive.runs().size());
        assertFalse(archive.runs().getFirst().complete());
        var latest = archive.runs().getLast();
        assertEquals(26, latest.observations().size());
        assertTrue(latest.complete());
        assertTrue(report.matches(latest));
        assertEquals(EvidenceLog.State.NEW, latest.findings().getFirst().state());
        assertTrue(output.contains("26 observations"));
        assertTrue(latest.durationMillis() >= 0);
        assertFalse(MAPPER.writeValueAsString(archive).contains("+int x"));
        Files.write(evidence, MAPPER.writeValueAsBytes(new ReviewStore.Tests(BASE, BASE, 90, 0, 0)));
        poller.poll(apiClient, externalReview, folder);
        var fresh = nextResult("failure", "🟡 Improvements suggested").at("/output/summary").asString();
        assertFalse(fresh.contains("90 passed"));
        assertTrue(fresh.contains("Still open"));
    }

    @Test
    void changedPolicyBaseEngineOrPrCannotInheritFindings(@TempDir Path folder) throws Exception {
        var store = new ReviewStore(folder, PLAN, "current");
        var context = store.load();
        var patch = new Patch("src/App.java", "+int x");
        var initialResult = externalReview.review(POLICY, List.of(patch), () -> {}, context);
        store.record(100, context, initialResult, 20);
        var clean = new DiffReview((files, rows) -> {
            var result = new LinkedHashMap<String, Note>();
            for (var id : rows) result.put(id, new Note("2", 1, "Looks good.", ""));
            return result;
        });
        var otherBase = new ReviewPlan(41, 7, "ef".repeat(20), HEAD, List.of(), POLICY);
        var otherPr = new ReviewPlan(41, 8, BASE, HEAD, List.of(), POLICY);
        var otherPolicy = new ReviewPlan(41, 7, BASE, HEAD, List.of(),
                new ReviewPolicy(false, Map.of()));
        for (var other : List.of(new ReviewStore(folder, otherBase, "current"),
                new ReviewStore(folder, otherPr, "current"), new ReviewStore(folder, otherPolicy, "current"),
                new ReviewStore(folder, PLAN, "other"))) {
            assertTrue(clean.review(POLICY, List.of(patch), () -> {}, other.load()).status().allowsMerge());
        }
        assertFalse(clean.review(POLICY, List.of(patch), () -> {}, store.load()).status().allowsMerge());
    }

    @Test
    void skippedResultsAndChangedEvidenceAreNotPasses(@TempDir Path folder) throws Exception {
        var evidence = folder.resolve("tests-41-7.json");
        var before = new ReviewStore(folder, PLAN, "current");
        Files.write(evidence, MAPPER.writeValueAsBytes(new ReviewStore.Tests(HEAD, BASE, 15, 0, 1)));
        assertFalse(before.unchanged());
        assertTrue(new ReviewStore(folder, PLAN, "current").blockingTests().contains("1 skipped"));
        Files.writeString(evidence, "null");
        assertThrows(IOException.class, () -> new ReviewStore(folder, PLAN, "current"));
    }

    @Test
    void publicationRetryDoesNotChargeTwice(@TempDir Path folder) throws Exception {
        var target = new PullRequestPoller.Target(19, 41, "team/device", POLICY);
        var poller = new PullRequestPoller(51, List.of(target));
        rejectPublication = true;
        assertThrows(IOException.class, () -> poller.poll(apiClient, externalReview, folder));
        assertEquals(1, analyses);
        var store = new ReviewStore(folder, PLAN, externalReview.engine());
        assertEquals(1, store.previous().open().size());
        assertEquals(1, store.archive().runs().size());
        rejectPublication = false;
        poller.poll(apiClient, externalReview, folder);
        nextResult("failure", "🟡 Improvements suggested");
        assertEquals(1, analyses);
        assertEquals(1, store.archive().runs().size());
    }

    @Test
    void failedLocalPublicationRecordCannotGiveGitHubAGreenCheck(@TempDir Path folder) throws Exception {
        var poller = new PullRequestPoller(51, List.of(new PullRequestPoller.Target(19, 41, "team/device", POLICY)));
        Files.createDirectory(folder.resolve("state-41-7.json"));
        var clean = new DiffReview(new DiffReview.Model() {
            public ProviderProfile profile() { return OpenAiReview.PROFILE; }

            public Map<String, Note> inspect(List<Patch> files, List<String> ids) {
                var rows = new LinkedHashMap<String, Note>();
                for (String id : ids) rows.put(id, new Note("2", 1, "Verified synthetic review.", ""));
                return rows;
            }
        });
        poller.poll(apiClient, clean, folder);
        nextResult("failure", "🔵 Analysis unavailable");
    }

    @Test
    void busyPollerLeavesTheSamePrForItsOwner(@TempDir Path folder) throws Exception {
        var target = new PullRequestPoller.Target(19, 41, "team/device", POLICY);
        var poller = new PullRequestPoller(51, List.of(target));
        Path lock = Files.createFile(folder.resolve("poll-41-7.lock"));
        try (var channel = java.nio.channels.FileChannel.open(lock, java.nio.file.StandardOpenOption.WRITE);
             var held = channel.lock()) {
            poller.poll(apiClient, externalReview, folder);
            assertEquals(0, analyses);
            assertTrue(checks.isEmpty());
        }
        poller.poll(apiClient, externalReview, folder);
        nextResult("failure", "🟡 Improvements suggested");
        assertEquals(1, analyses);
    }

    @Test
    void interruptedAttemptWithoutAReceiptCannotHangOrRepeat(@TempDir Path folder) throws Exception {
        var target = new PullRequestPoller.Target(19, 41, "team/device", POLICY);
        var poller = new PullRequestPoller(51, List.of(target));
        poller.poll(apiClient, externalReview, folder);
        nextResult("failure", "🟡 Improvements suggested");
        lastPublished = runningCheck(101, java.time.Instant.now().toString());
        poller.poll(apiClient, externalReview, folder);
        assertTrue(checks.isEmpty());
        lastPublished = runningCheck(101, "2000-01-01T00:00:00Z");
        poller.poll(apiClient, externalReview, folder);
        nextResult("failure", "🔵 Analysis unavailable");
        assertEquals(1, analyses);
    }

    private JsonNode runningCheck(long id, String started) {
        return MAPPER.valueToTree(Map.of("id", id, "app", Map.of("id", 51), "head_sha", HEAD,
                "name", "PR Judge / Merge Gate", "status", "in_progress", "external_id", checkIdentity,
                "started_at", started));
    }

    @Test
    void pollingRecoversAfterAnOutageWithoutDuplicatingFailures() throws Exception {
        var target = new PullRequestPoller.Target(19, 41, "team/device", POLICY);
        var poller = new PullRequestPoller(51, List.of(target));
        offline = true;
        poller.poll(apiClient, review);
        nextResult("failure", "🔵 Analysis unavailable");
        poller.poll(apiClient, review);
        assertTrue(checks.isEmpty());
        offline = false;
        poller.poll(apiClient, review);
        nextResult("failure", "🟡 Improvements suggested");
        assertEquals(3, analyses);
    }

    @Test
    void switchingToExternalReviewRechecksOnceAndDoesNotRepeatAnApiError() throws Exception {
        var target = new PullRequestPoller.Target(19, 41, "team/device", POLICY);
        var poller = new PullRequestPoller(51, List.of(target));
        poller.poll(apiClient, review);
        nextResult("failure", "🟡 Improvements suggested");
        offline = true;
        poller.poll(apiClient, externalReview);
        var error = nextResult("failure", "🔵 Analysis unavailable");
        assertTrue(error.at("/output/summary").asString().contains("gpt-6.3-astra"));
        assertTrue(checkIdentity.startsWith("diff-v12/gpt-6.3-astra/"));
        poller.poll(apiClient, externalReview);
        assertEquals(2, analyses);
        assertTrue(checks.isEmpty());
    }

    @Test
    void externalReviewSkipsPrivateInternalAndUnknownVisibility() throws Exception {
        var target = new PullRequestPoller.Target(19, 41, "team/device", POLICY);
        var poller = new PullRequestPoller(51, List.of(target));
        for (String visibility : List.of("private", "internal", "")) {
            lastPublished = null;
            headVisibility = visibility;
            poller.poll(apiClient, externalReview);
            nextResult("failure", "🔵 Incomplete evidence");
        }
        lastPublished = null;
        headVisibility = "public";
        baseVisibility = "private";
        poller.poll(apiClient, externalReview);
        nextResult("failure", "🔵 Incomplete evidence");
        assertEquals(0, analyses);
    }

    @Test
    void changedHeadIsRejectedBeforeExternalRequest(@TempDir Path folder) throws Exception {
        moveHead = true;
        var target = new PullRequestPoller.Target(19, 41, "team/device", POLICY);
        new PullRequestPoller(51, List.of(target)).poll(apiClient, externalReview, folder);
        nextResult("failure", "🔵 Revision changed");
        var store = new ReviewStore(folder, PLAN, externalReview.engine());
        assertTrue(store.archive().runs().isEmpty());
        assertNull(store.previous());
        assertEquals(0, analyses);
    }

    @Test
    void newerAttemptOnSameCommitSuppressesOldPublicationAndHistory(@TempDir Path folder) throws Exception {
        var poller = new PullRequestPoller(51, List.of(new PullRequestPoller.Target(19, 41, "team/device", POLICY)));
        var late = new DiffReview(new DiffReview.Model() {
            public ProviderProfile profile() { return OpenAiReview.PROFILE; }

            public Map<String, Note> inspect(List<Patch> files, List<String> ids) {
                lastPublished = runningCheck(101, java.time.Instant.now().toString());
                var rows = new LinkedHashMap<String, Note>();
                for (String id : ids) rows.put(id, new Note("2", 1, "Verified synthetic review.", ""));
                return rows;
            }
        });
        poller.poll(apiClient, late, folder);
        assertTrue(checks.isEmpty());
        assertEquals(101, lastPublished.path("id").asLong());
        var store = new ReviewStore(folder, PLAN, late.engine());
        assertNull(store.previous());
        assertTrue(store.archive().runs().isEmpty());
    }

    @Test
    void onlyCompleteGreenFeedbackSucceeds() throws Exception {
        var target = new PullRequestPoller.Target(19, 41, "team/device", POLICY);
        var poller = new PullRequestPoller(51, List.of(target));
        var clean = new DiffReview((files, ids) -> {
            var notes = new LinkedHashMap<String, Note>();
            for (String id : ids) notes.put(id, new Note("2", 1, "Verified static review.", ""));
            return notes;
        });
        poller.poll(apiClient, clean);
        nextResult("success", "🟢 No findings");
    }

    @Test
    void aDifferentPublisherCannotSuppressTheAppsOwnCheck() throws Exception {
        var target = new PullRequestPoller.Target(19, 41, "team/device", POLICY);
        new PullRequestPoller(51, List.of(target)).poll(apiClient, review);
        nextResult("failure", "🟡 Improvements suggested");
        new PullRequestPoller(52, List.of(target)).poll(apiClient, review);
        nextResult("failure", "🟡 Improvements suggested");
        assertThrows(IllegalArgumentException.class, () -> new PullRequestPoller(51, List.of(target, target)));
    }

    @Test
    void missingFirstLookupRetriesPublicationOfTheSameCheck() throws Exception {
        emptyLookups = 1;
        assertEquals(202, post("pull_request", "opened", "visible-late", null));
        nextResult("failure", "🟡 Improvements suggested");
        assertEquals(2, checkLookups);
        assertEquals(1, starts);
        assertEquals(1, analyses);
        assertEquals(204, post("pull_request", "opened", "visible-late", null));
        assertTrue(checks.isEmpty());
    }

    @Test
    void aHeadChangeWhileWaitingCannotPublishAnApproval() throws Exception {
        emptyLookups = 1;
        moveDuringLookup = true;
        var clean = new DiffReview((files, ids) -> {
            var notes = new LinkedHashMap<String, Note>();
            for (String id : ids) notes.put(id, new Note("2", 1, "Verified synthetic patch.", ""));
            return notes;
        });
        var repository = apiClient.connect(19, 41, "team/device");
        new PullRequestCheck(repository, 41, POLICY, clean).run(7);
        nextResult("failure", "🔵 Revision changed");
        assertEquals(1, starts);
        assertEquals(2, checkLookups);
    }

    @Test
    void exhaustedLookupsLeaveTheDeliveryEligibleForRedelivery(@TempDir Path directory) throws Exception {
        emptyLookups = Integer.MAX_VALUE;
        var job = new GitHubEvents.Job("absent", "pull_request", 19, 41, "team/device", 7, "");
        var next = new GitHubEvents.Job("next", "pull_request", 19, 41, "team/device", 7, "");
        var progressed = new CountDownLatch(1);
        try (var queue = new DeliveryQueue(directory, item -> {
            if (item.equals(job)) events.process(item);
            else progressed.countDown();
        })) {
            queue.start();
            assertEquals(202, queue.enqueue(job));
            assertEquals(202, queue.enqueue(next));
            assertTrue(progressed.await(6, TimeUnit.SECONDS));
        }
        assertEquals(3, checkLookups);
        assertEquals(1, starts);
        assertEquals(1, analyses);
        assertTrue(checks.isEmpty());
        try (var reopened = new DeliveryQueue(directory, events::process)) {
            assertEquals(204, reopened.enqueue(next));
            assertEquals(202, reopened.enqueue(job));
        }
    }

    @Test
    void pendingWebhookSurvivesRestartAndCompletedDeliveryStaysDeduplicated() throws Exception {
        bot.close();
        var job = new GitHubEvents.Job("recover", "pull_request", 19, 41, "team/device", 7, "");
        try (var queue = new DeliveryQueue(inbox, events::process)) {
            assertEquals(202, queue.enqueue(job));
            assertEquals(204, queue.enqueue(job));
            assertThrows(IOException.class, () -> new DeliveryQueue(inbox, events::process));
        }
        bot = new WebhookServer(local, SECRET, events, inbox);
        bot.start();
        nextResult("failure", "🟡 Improvements suggested");
        bot.close();
        bot = new WebhookServer(local, SECRET, events, inbox);
        bot.start();
        assertEquals(204, post("pull_request", "opened", "recover", null));
        assertEquals(1, analyses);
        String saved = Files.readString(inbox.resolve("webhooks.json"));
        assertFalse(saved.contains(INSTALLATION_TOKEN));
        assertFalse(saved.contains("int x"));
    }

    @Test
    void failedDeliveryIsRetriedAndOtherRepositoriesCanRun(@TempDir Path dir) throws Exception {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var other = new CountDownLatch(1);
        var recovered = new CountDownLatch(1);
        try (var queue = new DeliveryQueue(dir, job -> {
            if (job.repository() == 45) {
                other.countDown();
                return;
            }
            if (!other.await(3, TimeUnit.SECONDS)) throw new AssertionError("Blocked repository");
            if (attempts.incrementAndGet() == 1) throw new IOException("Synthetic interruption");
            recovered.countDown();
        })) {
            queue.start();
            assertEquals(202, queue.enqueue(new GitHubEvents.Job("a", "pull_request", 19, 41, "team/device", 7, "")));
            assertEquals(202, queue.enqueue(new GitHubEvents.Job("b", "pull_request", 19, 45, "team/other", 9, "")));
            assertTrue(recovered.await(6, TimeUnit.SECONDS));
            assertEquals(2, attempts.get());
        }
    }

    @Test
    void signedDeliveryUsesThePatchAndIgnoresHumanReviewEvents() throws Exception {
        assertEquals(401, post("pull_request", "opened", "attempt-1", "sha256=" + "00".repeat(32)));
        assertEquals(202, post("pull_request", "opened", "attempt-1", null));
        assertEquals(204, post("pull_request", "opened", "attempt-1", null));
        nextResult("failure", "🟡 Improvements suggested");
        assertEquals(204, post("pull_request_review", "submitted", "attempt-2", null));
        assertEquals(204, post("check_run", "completed", "attempt-3", null));
        assertTrue(checks.isEmpty());
    }

    @Test
    void unconfiguredRepositoryNeverSendsPatchesToTheModel() throws Exception {
        secondRepository = true;
        assertEquals(202, post("pull_request", "ready_for_review", "foreign-policy", null));
        nextResult("failure", "🔵 Incomplete evidence");
        assertEquals(0, analyses);
    }

    @Test
    void updatedHeadAndIncompleteInventoryCannotPass() throws Exception {
        moveHead = true;
        assertEquals(202, post("pull_request", "synchronize", "update", null));
        var stale = nextResult("failure", "🔵 Revision changed");
        assertFalse(stale.at("/output/summary").asString().contains("timeoutMillis"));
        moveHead = false;
        incomplete = true;
        assertEquals(202, post("pull_request", "reopened", "retry", null));
        nextResult("failure", "🔵 Incomplete evidence");
    }

    @Test
    void basePushAndRerequestRecheckOpenPulls() throws Exception {
        assertEquals(202, post("push", "", "base", null));
        nextResult("failure", "🟡 Improvements suggested");
        assertEquals(202, post("check_run", "rerequested", "retry", null));
        nextResult("failure", "🟡 Improvements suggested");
    }

    private JsonNode nextResult(String conclusion, String title) throws InterruptedException {
        JsonNode result = checks.poll(6, TimeUnit.SECONDS);
        assertNotNull(result);
        assertEquals(conclusion, result.path("conclusion").asString());
        assertEquals(title, result.at("/output/title").asString());
        return result;
    }

    private int post(String event, String action, String delivery, String override) throws Exception {
        var payload = Map.of("action", action, "installation", Map.of("id", 19),
                "repository", Map.of("id", repositoryId(), "full_name", "team/device"), "pull_request", Map.of("number", 7),
                "check_run", Map.of("name", "PR Judge / Merge Gate", "head_sha", HEAD), "ref", "refs/heads/main");
        byte[] body = MAPPER.writeValueAsBytes(payload);
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET, "HmacSHA256"));
        String signature = "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
        URI endpoint = URI.create("http://127.0.0.1:" + bot.port() + "/github");
        var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5))
                .header("X-GitHub-Event", event).header("X-GitHub-Delivery", delivery)
                .header("X-Hub-Signature-256", override == null ? signature : override)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private int repositoryId() {
        return secondRepository ? 42 : 41;
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (rejectPublication && exchange.getRequestMethod().equals("PATCH")) {
                lastPublished = runningCheck(100, java.time.Instant.now().toString());
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            byte[] bytes;
            try {
                bytes = MAPPER.writeValueAsBytes(route(exchange));
            } catch (Throwable unexpected) {
                failures.add(unexpected);
                exchange.sendResponseHeaders(500, -1);
                return;
            }
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private Map<String, Object> visibility(String visibility) {
        if (visibility.isBlank()) return Map.of("id", repositoryId());
        return Map.of("id", repositoryId(), "private", visibility.equals("private"), "visibility", visibility);
    }

    private Object route(HttpExchange exchange) throws Exception {
        String path = exchange.getRequestURI().getPath();
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (path.equals("/app/installations/19/access_tokens")) {
            String jwt = auth.substring("Bearer ".length());
            int split = jwt.lastIndexOf('.');
            var verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(publicKey);
            verifier.update(jwt.substring(0, split).getBytes(UTF_8));
            assertTrue(verifier.verify(Base64.getUrlDecoder().decode(jwt.substring(split + 1))));
            var request = MAPPER.readTree(exchange.getRequestBody());
            assertEquals(repositoryId(), request.at("/repository_ids/0").asInt());
            assertEquals("write", request.at("/permissions/checks").asString());
            assertEquals("read", request.at("/permissions/pull_requests").asString());
            assertEquals(2, request.path("permissions").size());
            return Map.of("token", INSTALLATION_TOKEN);
        }
        assertEquals("Bearer " + INSTALLATION_TOKEN, auth);
        if (path.equals("/repos/team/device/commits/" + HEAD + "/check-runs")) {
            assertTrue(exchange.getRequestURI().getQuery().contains("app_id="));
            checkLookups++;
            if (checkLookups <= emptyLookups) {
                if (moveDuringLookup) {
                    reads = 1;
                    moveHead = true;
                }
                return Map.of("check_runs", List.of());
            }
            return Map.of("check_runs", lastPublished == null ? List.of() : List.of(lastPublished));
        }
        return switch (path) {
            case "/repos/team/device/pulls" -> List.of(Map.of("number", 7, "head", Map.of("sha", HEAD)));
            case PR -> Map.of("state", "open", "user", Map.of("id", 9), "changed_files", incomplete ? 2 : 1,
                    "draft", draft, "head", Map.of("sha", moveHead && ++reads > 1 ? BASE : HEAD,
                            "repo", visibility(headVisibility)),
                    "base", Map.of("sha", baseCommit, "ref", "main", "repo", visibility(baseVisibility)));
            case PR + "/files" -> List.of(Map.of("filename", "src/App.java", "additions", 1,
                    "deletions", 0, "patch", "@@ -0,0 +1 @@\n+int x = 50;"));
            case CHECKS -> {
                starts++;
                var data = MAPPER.readTree(exchange.getRequestBody());
                assertEquals("POST", exchange.getRequestMethod());
                assertEquals("PR Judge / Merge Gate", data.path("name").asString());
                assertEquals(HEAD, data.path("head_sha").asString());
                checkIdentity = data.path("external_id").asString();
                lastPublished = runningCheck(100, java.time.Instant.now().toString());
                yield Map.of("id", 100, "app", Map.of("id", 51));
            }
            case CHECKS + "/100", CHECKS + "/101" -> {
                assertEquals("PATCH", exchange.getRequestMethod());
                var completed = MAPPER.readTree(exchange.getRequestBody());
                lastPublished = MAPPER.valueToTree(Map.of("id", 100, "app", Map.of("id", 51), "head_sha", HEAD,
                        "name", "PR Judge / Merge Gate", "status", "completed", "external_id", checkIdentity,
                        "conclusion", completed.path("conclusion").asString(), "output", completed.path("output")));
                checks.add(completed);
                yield Map.of("id", 100);
            }
            default -> throw new AssertionError(path);
        };
    }
}
