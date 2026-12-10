package io.github.gennady73.castle.forge.gitlab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.policy.Profile;
import io.github.gennady73.castle.policy.Verdict;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Runs the gate and the sweep against a fake GitLab that serves the v4 API paths the adapter uses. */
class GitLabGateTest {

    private static final Path EX = Path.of("..", "examples", "orders-warehouse");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String P = "/api/v4/projects/group%2Fwarehouse";

    private HttpServer server;
    /** path -> JSON body for GET. */
    private final Map<String, String> routes = new ConcurrentHashMap<>();
    /** "METHOD path body" of every write. */
    private final List<String> writes = new CopyOnWriteArrayList<>();
    private final List<String> tokens = new CopyOnWriteArrayList<>();
    private GitLabApi api;
    private Verdict verdict;
    private Catalog catalog;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            tokens.add(ex.getRequestHeaders().getFirst("PRIVATE-TOKEN"));
            String path = ex.getRequestURI().getRawPath();
            String query = ex.getRequestURI().getRawQuery();
            String body;
            int status = 200;
            if (ex.getRequestMethod().equals("GET")) {
                body = routes.get(path);
                if (body == null) {
                    status = 404;
                    body = "{}";
                } else if (query != null && query.contains("page=") && !query.contains("page=1")) {
                    body = "[]";
                }
            } else {
                writes.add(ex.getRequestMethod() + " " + path + " "
                        + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                body = "{}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        api = new GitLabApi("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v4/", "group/warehouse", "glpat-test");

        Profile profile = Profile.fromYaml(Files.readString(EX.resolve("profile.yaml")));
        catalog = Catalog.fromJson(Files.readString(EX.resolve("catalog.json")));
        verdict = new Castle().check("warehouse-service.asyncapi.yaml",
                Files.readString(EX.resolve("warehouse-service.asyncapi.yaml")), profile, catalog);
        assertEquals(Verdict.Outcome.NEEDS_APPROVAL, verdict.verdict());

        routes.put(P + "/merge_requests/7", "{\"iid\":7,\"author\":{\"username\":\"wen\"},\"sha\":\"abc\",\"title\":\"Warehouse\"}");
        routes.put(P + "/merge_requests", "[{\"iid\":7,\"author\":{\"username\":\"wen\"},\"sha\":\"abc\"}]");
        routes.put(P + "/repository/commits/abc", "{\"committed_date\":\"2026-12-09T10:00:00.000+01:00\"}");
        routes.put(P + "/merge_requests/7/notes", "[]");
        routes.put(P + "/merge_requests/7/versions",
                "[{\"id\":2,\"head_commit_sha\":\"abc\",\"created_at\":\"2026-12-09T09:00:30.000Z\"},"
                        + "{\"id\":1,\"head_commit_sha\":\"old\",\"created_at\":\"2026-12-09T08:00:00.000Z\"}]");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void approvedBy(String... userAndTime) {
        StringBuilder sb = new StringBuilder("{\"approved\":true,\"approved_by\":[");
        for (int i = 0; i < userAndTime.length; i += 2) {
            sb.append(i == 0 ? "" : ",").append("{\"user\":{\"username\":\"").append(userAndTime[i])
                    .append("\"},\"approved_at\":\"").append(userAndTime[i + 1]).append("\"}");
        }
        routes.put(P + "/merge_requests/7/approvals", sb.append("]}").toString());
    }

    @Test
    void requesterAndTeammateDoNotSatisfyTheOwnerApproval() throws Exception {
        approvedBy("wen", "2026-12-09T09:30:00Z", "will", "2026-12-09T09:31:00Z");
        ApprovalResult r = new GitLabGate(api).evaluate(7, verdict, catalog);
        assertEquals(ApprovalResult.Outcome.WAITING, r.outcome(), r.toString());
        assertEquals("glpat-test", tokens.get(0));
    }

    @Test
    void ownerApprovalAfterTheHeadCommitMakesItMergeable() throws Exception {
        approvedBy("will", "2026-12-09T09:31:00Z", "olivia", "2026-12-09T09:45:00Z");
        ApprovalResult r = new GitLabGate(api).evaluate(7, verdict, catalog);
        assertEquals(ApprovalResult.Outcome.MERGEABLE, r.outcome(), r.toString());
    }

    @Test
    void approvalsGivenBeforeTheLatestCommitAreStale() throws Exception {
        // The head commit is 09:00Z; olivia approved at 08:59Z, before it.
        approvedBy("olivia", "2026-12-09T08:59:00Z");
        ApprovalResult r = new GitLabGate(api).evaluate(7, verdict, catalog);
        assertEquals(ApprovalResult.Outcome.WAITING, r.outcome());
        assertTrue(r.messages().stream().anyMatch(m -> m.contains("before the latest commit: olivia")), r.messages().toString());
        assertTrue(r.messages().stream().anyMatch(m -> m.contains("revoke your approval")), r.messages().toString());
    }

    @Test
    void backdatedCommitDoesNotRescueAnOldApproval() throws Exception {
        // Found on the sandbox: the author pushed a commit dated before olivia's approval.
        // GitLab recorded the push at 09:50Z, so her 09:45Z approval is stale.
        routes.put(P + "/repository/commits/abc", "{\"committed_date\":\"2026-12-09T07:00:00.000Z\"}");
        routes.put(P + "/merge_requests/7/versions",
                "[{\"id\":3,\"head_commit_sha\":\"abc\",\"created_at\":\"2026-12-09T09:50:00.000Z\"}]");
        approvedBy("olivia", "2026-12-09T09:45:00Z");
        ApprovalResult r = new GitLabGate(api).evaluate(7, verdict, catalog);
        assertEquals(ApprovalResult.Outcome.WAITING, r.outcome(), r.toString());
    }

    @Test
    void approvalsWaitUntilGitLabRecordsThePush() throws Exception {
        routes.put(P + "/repository/commits/abc", "{\"committed_date\":\"2026-12-09T07:00:00.000Z\"}");
        routes.put(P + "/merge_requests/7/versions",
                "[{\"id\":1,\"head_commit_sha\":\"old\",\"created_at\":\"2026-12-09T08:00:00.000Z\"}]");
        approvedBy("olivia", "2026-12-09T09:45:00Z");
        assertEquals(ApprovalResult.Outcome.WAITING, new GitLabGate(api).evaluate(7, verdict, catalog).outcome());
    }

    @Test
    void staleMessageLeavesOutTheAuthor() throws Exception {
        approvedBy("wen", "2026-12-09T08:58:00Z", "olivia", "2026-12-09T08:59:00Z");
        ApprovalResult r = new GitLabGate(api).evaluate(7, verdict, catalog);
        assertTrue(r.messages().stream().anyMatch(m -> m.contains("latest commit: olivia.")), r.messages().toString());
    }

    @Test
    void noteIsCreatedOnceThenUpdated() throws Exception {
        GitLabGate gate = new GitLabGate(api);
        gate.upsertNote(7, "approvals", "first");
        assertEquals(1, writes.size());
        assertTrue(writes.get(0).startsWith("POST " + P + "/merge_requests/7/notes "), writes.get(0));
        assertTrue(writes.get(0).contains("<!-- castle:approvals -->\\nfirst"), writes.get(0));

        routes.put(P + "/merge_requests/7/notes",
                "[{\"id\":1,\"body\":\"hello\"},{\"id\":42,\"body\":\"<!-- castle:approvals -->\\nfirst\"}]");
        gate.upsertNote(7, "approvals", "first");
        assertEquals(1, writes.size(), "unchanged note must not be rewritten");
        gate.upsertNote(7, "approvals", "second");
        assertEquals(2, writes.size());
        assertTrue(writes.get(1).startsWith("PUT " + P + "/merge_requests/7/notes/42 "), writes.get(1));
    }

    @Test
    void sweepRetriesOnlyGatesWhoseApprovalsAreNowEnough() throws Exception {
        routes.put(P + "/merge_requests/7/pipelines", "[{\"id\":900,\"sha\":\"abc\",\"status\":\"failed\"}]");
        routes.put(P + "/pipelines/900/jobs",
                "[{\"id\":901,\"name\":\"castle-check\",\"status\":\"success\"},"
                        + "{\"id\":902,\"name\":\"castle-approvals\",\"status\":\"failed\"}]");
        routes.put(P + "/jobs/901/artifacts/castle/verdict.json", JSON.writeValueAsString(verdict));

        approvedBy("will", "2026-12-09T09:31:00Z");
        List<GitLabGate.SweepLine> lines = new GitLabGate(api).sweep("castle-check", "castle-approvals",
                "castle/verdict.json", catalog);
        assertEquals("waiting", lines.get(0).action(), lines.toString());
        assertTrue(lines.get(0).detail().contains("needs team-orders"), lines.toString());
        assertTrue(writes.isEmpty(), writes.toString());

        approvedBy("will", "2026-12-09T09:31:00Z", "olivia", "2026-12-09T09:45:00Z");
        lines = new GitLabGate(api).sweep("castle-check", "castle-approvals", "castle/verdict.json", catalog);
        assertEquals("retried", lines.get(0).action(), lines.toString());
        assertEquals(List.of("POST " + P + "/jobs/902/retry "), writes);
    }
}
