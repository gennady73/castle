package io.github.gennady73.castle.forge.github;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

/** Runs the gate against a fake GitHub that serves the REST paths the adapter uses. */
class GitHubGateTest {

    private static final Path EX = Path.of("..", "examples", "orders-warehouse");
    private static final String R = "/repos/acme/warehouse";

    private HttpServer server;
    private final Map<String, String> routes = new ConcurrentHashMap<>();
    private final List<String> writes = new CopyOnWriteArrayList<>();
    private final List<String> auth = new CopyOnWriteArrayList<>();
    private GitHubApi api;
    private Verdict verdict;
    private Catalog catalog;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            auth.add(ex.getRequestHeaders().getFirst("Authorization"));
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
        api = new GitHubApi("http://127.0.0.1:" + server.getAddress().getPort() + "/", "acme/warehouse", "ghs_test");

        Profile profile = Profile.fromYaml(Files.readString(EX.resolve("profile.yaml")));
        catalog = Catalog.fromJson(Files.readString(EX.resolve("catalog.json")));
        verdict = new Castle().check("warehouse-service.asyncapi.yaml",
                Files.readString(EX.resolve("warehouse-service.asyncapi.yaml")), profile, catalog);
        routes.put(R + "/pulls/12", "{\"number\":12,\"user\":{\"login\":\"wen\"},\"head\":{\"sha\":\"head2\"}}");
        routes.put(R + "/issues/12/comments", "[]");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void reviews(String... loginStateCommit) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < loginStateCommit.length; i += 3) {
            sb.append(i == 0 ? "" : ",").append("{\"user\":{\"login\":\"").append(loginStateCommit[i])
                    .append("\"},\"state\":\"").append(loginStateCommit[i + 1])
                    .append("\",\"commit_id\":\"").append(loginStateCommit[i + 2]).append("\"}");
        }
        routes.put(R + "/pulls/12/reviews", sb.append("]").toString());
    }

    @Test
    void ownerApprovalOnTheHeadCommitMakesItMergeable() throws Exception {
        reviews("wen", "APPROVED", "head2", "olivia", "COMMENTED", "head2", "olivia", "APPROVED", "head2");
        ApprovalResult r = new GitHubGate(api).evaluate(12, verdict, catalog);
        assertEquals(ApprovalResult.Outcome.MERGEABLE, r.outcome(), r.toString());
        assertEquals("Bearer ghs_test", auth.get(0));
    }

    @Test
    void approvalOfAnEarlierCommitIsStale() throws Exception {
        reviews("olivia", "APPROVED", "head1");
        ApprovalResult r = new GitHubGate(api).evaluate(12, verdict, catalog);
        assertEquals(ApprovalResult.Outcome.WAITING, r.outcome());
        assertTrue(r.messages().stream().anyMatch(m -> m.contains("earlier commit: olivia")), r.messages().toString());
    }

    @Test
    void laterChangesRequestedOrDismissalWithdrawsTheApproval() throws Exception {
        reviews("olivia", "APPROVED", "head2", "olivia", "CHANGES_REQUESTED", "head2");
        assertEquals(ApprovalResult.Outcome.WAITING, new GitHubGate(api).evaluate(12, verdict, catalog).outcome());
        reviews("olivia", "APPROVED", "head2", "olivia", "DISMISSED", "head2");
        assertEquals(ApprovalResult.Outcome.WAITING, new GitHubGate(api).evaluate(12, verdict, catalog).outcome());
    }

    @Test
    void requesterNeverCounts() throws Exception {
        reviews("wen", "APPROVED", "head2", "will", "APPROVED", "head2");
        assertEquals(ApprovalResult.Outcome.WAITING, new GitHubGate(api).evaluate(12, verdict, catalog).outcome());
    }

    @Test
    void commentIsCreatedOnceThenUpdated() throws Exception {
        GitHubGate gate = new GitHubGate(api);
        gate.upsertComment(12, "approvals", "first");
        assertTrue(writes.get(0).startsWith("POST " + R + "/issues/12/comments "), writes.get(0));
        routes.put(R + "/issues/12/comments", "[{\"id\":77,\"body\":\"<!-- castle:approvals -->\\nfirst\"}]");
        gate.upsertComment(12, "approvals", "first");
        assertEquals(1, writes.size());
        gate.upsertComment(12, "approvals", "second");
        assertTrue(writes.get(1).startsWith("PATCH " + R + "/issues/comments/77 "), writes.get(1));
    }
}
