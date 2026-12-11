package io.github.gennady73.castle.forge.gitlab;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.github.gennady73.castle.recertify.Recertification;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A recertification round against a fake GitLab issues API. */
class GitLabRecertifyTest {

    private static final Instant NOW = Instant.parse("2027-03-01T00:00:00Z");
    private HttpServer server;
    private final AtomicReference<String> issuesJson = new AtomicReference<>("[]");
    private final List<String> writes = new CopyOnWriteArrayList<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private GitLabRecertify start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body;
            if (ex.getRequestMethod().equals("GET")) {
                String q = ex.getRequestURI().getRawQuery();
                body = q != null && q.contains("page=1") ? issuesJson.get() : "[]";
            } else {
                writes.add(ex.getRequestMethod() + " " + ex.getRequestURI().getRawPath() + " "
                        + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                body = "{\"iid\":12}";
            }
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        return new GitLabRecertify(new GitLabApi("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v4", "7", "t"));
    }

    private static Recertification.TeamReview review() {
        return new Recertification.TeamReview("team-orders", 90, List.of(new Recertification.Item("orders.created.v1",
                "internal", "warehouse-service", "team-warehouse", List.of("Read"), List.of())));
    }

    private static String issue(String state, String created, String closed, String labels) {
        return "{\"iid\":5,\"title\":\"x\",\"description\":\"<!-- castle-recertify team=team-orders -->\\nbody\","
                + "\"state\":\"" + state + "\",\"created_at\":\"" + created + "\",\"closed_at\":"
                + (closed == null ? "null" : "\"" + closed + "\"") + ",\"labels\":[" + labels + "]}";
    }

    @Test
    void opensAnIssueWhenNoneWasEverClosed() throws Exception {
        List<GitLabRecertify.Line> lines = start().run(List.of(review()), NOW, false);
        assertEquals("team-orders: opened #12", lines.get(0).toString());
        assertEquals(1, writes.size());
        assertTrue(writes.get(0).startsWith("POST /api/v4/projects/7/issues "), writes.get(0));
        assertTrue(writes.get(0).contains("castle-recertify,team-orders"), writes.get(0));
    }

    @Test
    void aRecentlyClosedIssueMeansCertified() throws Exception {
        issuesJson.set("[" + issue("closed", "2027-01-01T00:00:00Z", "2027-01-10T00:00:00Z", "") + "]");
        List<GitLabRecertify.Line> lines = start().run(List.of(review()), NOW, false);
        assertTrue(lines.get(0).action().startsWith("certified until 2027-04-10"), lines.toString());
        assertTrue(writes.isEmpty());
    }

    @Test
    void anOldClosedIssueStartsANewRound() throws Exception {
        issuesJson.set("[" + issue("closed", "2026-09-01T00:00:00Z", "2026-09-10T00:00:00Z", "") + "]");
        assertEquals("opened", start().run(List.of(review()), NOW, false).get(0).action());
    }

    @Test
    void anIssueOpenLongerThanThePeriodIsLabelledOverdueOnce() throws Exception {
        issuesJson.set("[" + issue("opened", "2026-11-01T00:00:00Z", null, "\"castle-recertify\"") + "]");
        GitLabRecertify round = start();
        assertEquals("overdue", round.run(List.of(review()), NOW, false).get(0).action());
        assertEquals(2, writes.size());
        assertTrue(writes.get(0).startsWith("PUT /api/v4/projects/7/issues/5 ") && writes.get(0).contains("castle-overdue"));
        writes.clear();
        issuesJson.set("[" + issue("opened", "2026-11-01T00:00:00Z", null, "\"castle-recertify\",\"castle-overdue\"") + "]");
        assertEquals("waiting", round.run(List.of(review()), NOW, false).get(0).action());
        assertTrue(writes.isEmpty());
    }

    @Test
    void dryRunWritesNothing() throws Exception {
        assertEquals("would open", start().run(List.of(review()), NOW, true).get(0).action());
        assertTrue(writes.isEmpty());
    }
}
