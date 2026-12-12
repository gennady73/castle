package io.github.gennady73.castle.atlassian;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A developer's request mirrored from its merge request, against one in-memory Jira issue. */
class JiraRequestsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    /** The default team-managed Kanban workflow: any status to any status. */
    private static final List<String> STATUSES = List.of("To Do", "In Progress", "In Review", "Done");

    private HttpServer server;
    private JiraApi api;
    private String status = "To Do";
    private final List<String> labels = new ArrayList<>();
    private final List<ObjectNode> comments = new ArrayList<>();
    private final List<String> writes = new ArrayList<>();
    private List<String> workflow = STATUSES;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        api = new JiraApi("http://127.0.0.1:" + server.getAddress().getPort(), "me@example.com", "t");
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private synchronized void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getRawPath();
        byte[] raw = ex.getRequestBody().readAllBytes();
        JsonNode in = raw.length == 0 ? null : JSON.readTree(raw);
        if (!method.equals("GET")) {
            writes.add(method + " " + path);
        }
        String out = "{}";
        int code = 200;
        if (method.equals("GET") && path.equals("/rest/api/3/issue/KAAS-5")) {
            ObjectNode f = JSON.createObjectNode().put("summary", "Consume orders.created.v1");
            f.putObject("status").put("name", status).putObject("statusCategory").put("key", status.equals("Done") ? "done" : "new");
            ArrayNode l = f.putArray("labels");
            labels.forEach(l::add);
            out = JSON.createObjectNode().put("key", "KAAS-5").set("fields", f).toString();
        } else if (method.equals("GET") && path.endsWith("/comment")) {
            ObjectNode r = JSON.createObjectNode();
            ArrayNode a = r.putArray("comments");
            comments.forEach(a::add);
            out = r.toString();
        } else if (method.equals("POST") && path.endsWith("/comment")) {
            ObjectNode c = JSON.createObjectNode().put("id", String.valueOf(100 + comments.size()));
            c.set("body", in.path("body"));
            comments.add(c);
            code = 201;
        } else if (method.equals("PUT") && path.contains("/comment/")) {
            String id = path.substring(path.lastIndexOf('/') + 1);
            comments.stream().filter(c -> c.path("id").asText().equals(id)).forEach(c -> c.set("body", in.path("body")));
        } else if (method.equals("GET") && path.endsWith("/transitions")) {
            ObjectNode r = JSON.createObjectNode();
            ArrayNode a = r.putArray("transitions");
            for (int i = 0; i < workflow.size(); i++) {
                if (!workflow.get(i).equals(status)) {
                    a.addObject().put("id", String.valueOf(11 + i)).put("name", workflow.get(i)).putObject("to").put("name", workflow.get(i));
                }
            }
            out = r.toString();
        } else if (method.equals("POST") && path.endsWith("/transitions")) {
            status = workflow.get(Integer.parseInt(in.path("transition").path("id").asText()) - 11);
            code = 204;
            out = "";
        } else if (method.equals("PUT") && path.equals("/rest/api/3/issue/KAAS-5")) {
            in.path("update").path("labels").forEach(op -> labels.add(op.path("add").asText()));
            code = 204;
            out = "";
        } else {
            code = 404;
        }
        byte[] b = out.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(code, b.length == 0 ? -1 : b.length);
        if (b.length > 0) {
            ex.getResponseBody().write(b);
        }
        ex.close();
    }

    @Test
    void findsKeysOfTheProjectOnly() {
        assertEquals(List.of("KAAS-5", "KAAS-12"),
                JiraRequests.keys("KAAS-5: consume orders (feature/kaas-12-orders, see OPS-3, KAAS-5)", "KAAS"));
        assertEquals(List.of(), JiraRequests.keys("XKAAS-5 KAAS-0 KAAS-", "KAAS"));
    }

    @Test
    void followsTheMergeRequestThroughTheWorkflowWithOneComment() throws Exception {
        JiraRequests r = new JiraRequests(api, null);
        String line = r.sync("KAAS-5", JiraRequests.Stage.IN_PROGRESS, "kaas/orders!7", "Check **FAIL**.");
        assertEquals("KAAS-5 (in-progress): commented; moved To Do -> In Progress", line);

        line = r.sync("KAAS-5", JiraRequests.Stage.AWAITING_APPROVAL, "kaas/orders!7", "Waiting for team-orders.");
        assertEquals("KAAS-5 (awaiting-approval): comment updated; moved In Progress -> In Review", line);
        assertEquals(1, comments.size());
        assertTrue(Adf.toText(comments.get(0).path("body")).contains("Waiting for team-orders."));

        line = r.sync("KAAS-5", JiraRequests.Stage.AWAITING_APPROVAL, "kaas/orders!7", "Waiting for team-orders.");
        assertEquals("KAAS-5 (awaiting-approval): already In Review", line);

        r.sync("KAAS-5", JiraRequests.Stage.DONE, "kaas/orders!7", "Merged.");
        assertEquals("Done", status);

        // An old pipeline rerun must not reopen it.
        String doneComment = Adf.toText(comments.get(0).path("body"));
        line = r.sync("KAAS-5", JiraRequests.Stage.IN_PROGRESS, "kaas/orders!7", "Check **FAIL**.");
        assertEquals("KAAS-5 (in-progress): left in Done (not moving back to In Progress; comment unchanged)", line);
        assertEquals("Done", status);
        assertEquals(doneComment, Adf.toText(comments.get(0).path("body")), "the comment still says merged");
    }

    @Test
    void aSecondMergeRequestGetsItsOwnComment() throws Exception {
        JiraRequests r = new JiraRequests(api, null);
        r.sync("KAAS-5", JiraRequests.Stage.IN_PROGRESS, "kaas/orders!7", "a");
        r.sync("KAAS-5", JiraRequests.Stage.IN_PROGRESS, "kaas/warehouse!3", "b");
        assertEquals(2, comments.size());
    }

    @Test
    void rejectedIsDonePlusALabel() throws Exception {
        String line = new JiraRequests(api, null).sync("KAAS-5", JiraRequests.Stage.REJECTED, "kaas/orders!7", "Closed.");
        assertEquals("KAAS-5 (rejected): commented; moved To Do -> Done; labelled castle-rejected", line);
        assertEquals(List.of("castle-rejected"), labels);
    }

    @Test
    void usesTheSitesOwnStatusNamesAndSaysWhenNoTransitionLeadsThere() throws Exception {
        workflow = List.of("Requested", "Building", "Awaiting Approval", "Provisioned");
        status = "Requested";
        JiraRequests r = new JiraRequests(api, Map.of(JiraRequests.Stage.REQUESTED, "Requested",
                JiraRequests.Stage.IN_PROGRESS, "Building", JiraRequests.Stage.AWAITING_APPROVAL, "Awaiting Approval",
                JiraRequests.Stage.DONE, "Provisioned"));
        assertTrue(r.sync("KAAS-5", JiraRequests.Stage.AWAITING_APPROVAL, "kaas/orders!7", "x").endsWith("moved Requested -> Awaiting Approval"));

        JiraRequests unmapped = new JiraRequests(api, null); // expects "In Review", which this workflow lacks
        String line = unmapped.sync("KAAS-5", JiraRequests.Stage.DONE, "kaas/orders!7", "x");
        assertTrue(line.endsWith("no transition from Awaiting Approval to Done; left as is"), line);
    }
}
