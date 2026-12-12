package io.github.gennady73.castle.atlassian;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.gennady73.castle.issues.ReportIssue;
import io.github.gennady73.castle.recertify.Recertification;
import io.github.gennady73.castle.recertify.RecertifyRound;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Castle's periodic controls against a small in-memory Jira Cloud. */
class JiraIssuesTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2027-03-01T00:00:00Z");

    private HttpServer server;
    private JiraApi api;
    /** key -> issue JSON as Jira returns it */
    private final Map<String, ObjectNode> issues = new LinkedHashMap<>();
    private final List<String> calls = new ArrayList<>();
    private final List<JsonNode> comments = new ArrayList<>();
    private String lastJql;
    private boolean refuseTaskLists;
    private boolean hideOnFirstSearch;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        api = new JiraApi("http://127.0.0.1:" + server.getAddress().getPort() + "/jira", "me@example.com", "t");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private synchronized void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getRawPath();
        String query = ex.getRequestURI().getRawQuery();
        JsonNode in = ex.getRequestBody().available() >= 0 ? readJson(ex) : null;
        calls.add(method + " " + path);
        int status = 200;
        String out = "{}";
        if (method.equals("GET") && path.equals("/rest/api/3/search/jql")) {
            lastJql = URLDecoder.decode(query.replaceAll(".*jql=([^&]*).*", "$1"), StandardCharsets.UTF_8);
            String label = lastJql.replaceAll(".*labels = \"([^\"]+)\".*", "$1");
            ArrayNode list = JSON.createArrayNode();
            boolean hide = hideOnFirstSearch;
            hideOnFirstSearch = false;
            issues.values().stream().filter(i -> !hide).filter(i -> i.path("fields").path("labels").toString().contains("\"" + label + "\""))
                    .forEach(list::add);
            ObjectNode r = JSON.createObjectNode().put("isLast", true);
            r.set("issues", list);
            out = r.toString();
        } else if (method.equals("POST") && path.equals("/rest/api/3/issue")) {
            if (refuseTaskLists && in.toString().contains("\"taskList\"")) {
                status = 400;
                out = "{\"errors\":{\"description\":\"taskList not allowed\"}}";
            } else {
                String key = "KAAS-" + (issues.size() + 1);
                ObjectNode f = (ObjectNode) in.path("fields").deepCopy();
                f.put("created", "2027-02-27T10:00:00.000+0200");
                f.putObject("status").put("name", "To Do").putObject("statusCategory").put("key", "new");
                issues.put(key, (ObjectNode) JSON.createObjectNode().put("key", key).set("fields", f));
                out = "{\"key\":\"" + key + "\"}";
            }
        } else if (method.equals("PUT") && path.startsWith("/rest/api/3/issue/")) {
            ObjectNode f = (ObjectNode) issues.get(path.substring("/rest/api/3/issue/".length())).path("fields");
            if (in.has("fields")) {
                f.set("description", in.path("fields").path("description"));
            }
            for (JsonNode op : in.path("update").path("labels")) {
                f.withArray("labels").add(op.path("add").asText());
            }
            status = 204;
            out = "";
        } else if (method.equals("POST") && path.endsWith("/comment")) {
            comments.add(in.path("body"));
            status = 201;
        } else {
            status = 404;
        }
        byte[] b = out.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, b.length == 0 ? -1 : b.length);
        if (b.length > 0) {
            ex.getResponseBody().write(b);
        }
        ex.close();
    }

    private static JsonNode readJson(HttpExchange ex) throws IOException {
        byte[] b = ex.getRequestBody().readAllBytes();
        return b.length == 0 ? JSON.createObjectNode() : JSON.readTree(b);
    }

    private void put(String key, String created, String statusCategory, String resolved, String... labels) {
        ObjectNode f = JSON.createObjectNode();
        f.put("summary", "Recertify team-orders");
        f.set("description", Adf.fromMarkdown("<!-- castle-recertify team=team-orders -->\nbody", true));
        f.put("created", created);
        f.putObject("status").put("name", "x").putObject("statusCategory").put("key", statusCategory);
        if (resolved != null) {
            f.put("resolutiondate", resolved);
        }
        ArrayNode l = f.putArray("labels");
        for (String s : labels) {
            l.add(s);
        }
        issues.put(key, (ObjectNode) JSON.createObjectNode().put("key", key).set("fields", f));
    }

    private static Recertification.TeamReview review() {
        return new Recertification.TeamReview("team-orders", 90, List.of(new Recertification.Item("orders.created.v1",
                "internal", "warehouse-service", "team-warehouse", List.of("Read"), List.of("warehouse"))));
    }

    @Test
    void opensOneJiraIssuePerTeamWithTickableGrants() throws Exception {
        List<RecertifyRound.Line> lines = new RecertifyRound(new JiraIssues(api, "KAAS", "Task").settle(java.time.Duration.ZERO)).run(List.of(review()), NOW, false);
        assertEquals("team-orders: opened KAAS-1", lines.get(0).toString());
        assertEquals("project = \"KAAS\" AND labels = \"castle-recertify\" ORDER BY created ASC", lastJql);
        JsonNode f = issues.get("KAAS-1").path("fields");
        assertEquals("Task", f.path("issuetype").path("name").asText());
        assertEquals("KAAS", f.path("project").path("key").asText());
        assertEquals("[\"castle-recertify\",\"team-orders\"]", f.path("labels").toString());
        String adf = f.path("description").toString();
        assertTrue(adf.contains("\"taskItem\"") && adf.contains("\"state\":\"TODO\""), adf);
        assertTrue(Adf.toText(f.path("description")).startsWith("castle-recertify team=team-orders"));

        // The next run finds it by its marker and waits.
        lines = new RecertifyRound(new JiraIssues(api, "KAAS", "Task").settle(java.time.Duration.ZERO)).run(List.of(review()), NOW, false);
        assertEquals("team-orders: waiting KAAS-1", lines.get(0).toString());
    }

    @Test
    void aRecentlyDoneIssueMeansCertified() throws Exception {
        put("KAAS-3", "2027-01-01T09:00:00.000+0200", "done", "2027-01-10T09:00:00.000+0200", "castle-recertify");
        var lines = new RecertifyRound(new JiraIssues(api, "KAAS", "Task").settle(java.time.Duration.ZERO)).run(List.of(review()), NOW, false);
        assertTrue(lines.get(0).action().startsWith("certified until 2027-04-10"), lines.toString());
        assertTrue(calls.stream().allMatch(c -> c.startsWith("GET")), calls.toString());
    }

    @Test
    void anIssueOpenTooLongIsLabelledOverdueAndCommentedOnce() throws Exception {
        put("KAAS-4", "2026-11-01T09:00:00.000+0200", "indeterminate", null, "castle-recertify");
        JiraIssues jira = new JiraIssues(api, "KAAS", "Task").settle(java.time.Duration.ZERO);
        assertEquals("team-orders: overdue KAAS-4", new RecertifyRound(jira).run(List.of(review()), NOW, false).get(0).toString());
        assertEquals(1, comments.size());
        assertTrue(Adf.toText(comments.get(0)).contains("overdue"));
        assertEquals("waiting", new RecertifyRound(jira).run(List.of(review()), NOW, false).get(0).action());
        assertEquals(1, comments.size());
    }

    @Test
    void aSearchThatHasNotCaughtUpDoesNotOpenADuplicate() throws Exception {
        // The first search misses the issue a run created a moment ago; the look before creating finds it.
        put("KAAS-9", "2027-02-28T09:00:00.000+0200", "new", null, "castle-recertify");
        hideOnFirstSearch = true;
        var lines = new RecertifyRound(new JiraIssues(api, "KAAS", "Task").settle(java.time.Duration.ZERO))
                .run(List.of(review()), NOW, false);
        assertEquals("team-orders: waiting KAAS-9", lines.get(0).toString());
        assertEquals(1, issues.size());
        assertTrue(calls.stream().noneMatch(c -> c.equals("POST /rest/api/3/issue")), calls.toString());
    }

    @Test
    void aReportFoundOnTheSecondLookSaysSo() throws Exception {
        String drift = "<!-- castle-no-drift cluster=prod -->\n### Drift on prod\n\n| Topic | Problem |\n|---|---|\n| `orders.x` | not in Git |\n";
        JiraIssues jira = new JiraIssues(api, "KAAS", "Task").settle(java.time.Duration.ZERO);
        assertEquals("opened KAAS-1", ReportIssue.upsert(jira, drift, "Drift on prod", "castle-no-drift", "No drift found."));
        hideOnFirstSearch = true;
        assertEquals("found KAAS-1", ReportIssue.upsert(jira, drift, "Drift on prod", "castle-no-drift", "No drift found."));
        assertEquals(1, issues.size());
    }

    @Test
    void fallsBackToBulletsWhenTheSiteRefusesActionItems() throws Exception {
        refuseTaskLists = true;
        var lines = new RecertifyRound(new JiraIssues(api, "KAAS", "Task").settle(java.time.Duration.ZERO)).run(List.of(review()), NOW, false);
        assertEquals("opened", lines.get(0).action());
        String adf = issues.get("KAAS-1").path("fields").path("description").toString();
        assertFalse(adf.contains("taskItem"), adf);
        assertTrue(adf.contains("☐ "), adf);
    }

    @Test
    void keepsOneIssuePerScanReport() throws Exception {
        JiraIssues jira = new JiraIssues(api, "KAAS", "Task").settle(java.time.Duration.ZERO);
        String clean = "<!-- castle-no-drift cluster=prod -->\n### Drift on prod\n\nNo drift found.\n";
        assertEquals("nothing to report", ReportIssue.upsert(jira, clean, "Drift on prod", "castle-no-drift", "No drift found."));
        String drift = "<!-- castle-no-drift cluster=prod -->\n### Drift on prod\n\n| Topic | Problem |\n|---|---|\n| `orders.x` | not in Git |\n";
        assertEquals("opened KAAS-1", ReportIssue.upsert(jira, drift, "Drift on prod", "castle-no-drift", "No drift found."));
        assertTrue(issues.get("KAAS-1").path("fields").path("description").toString().contains("\"table\""));
        assertEquals("unchanged KAAS-1", ReportIssue.upsert(jira, drift, "Drift on prod", "castle-no-drift", "No drift found."));
        assertEquals("updated KAAS-1", ReportIssue.upsert(jira, clean, "Drift on prod", "castle-no-drift", "No drift found."));
    }
}
