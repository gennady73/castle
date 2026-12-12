package io.github.gennady73.castle.atlassian;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.gennady73.castle.topology.Topology;
import io.github.gennady73.castle.topology.publish.TopologyPublisher;
import io.github.gennady73.castle.topology.publish.TopologyPublishers;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The Confluence publisher against a small in-memory Confluence Cloud. */
class ConfluencePublisherTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private HttpServer server;
    private String url;
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final List<String> authHeaders = new CopyOnWriteArrayList<>();
    // The one page this fake holds.
    private String pageId;
    private int pageVersion;
    private String pageBody;
    private String hashValue;
    private int hashVersion;
    private final List<String> attachments = new ArrayList<>();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        ConfluencePublisher.env = Map.of("CASTLE_CONFLUENCE_URL", url, "CASTLE_CONFLUENCE_USER", "me@example.com",
                "CASTLE_CONFLUENCE_TOKEN", "secret")::get;
    }

    @AfterEach
    void stop() {
        server.stop(0);
        ConfluencePublisher.env = System::getenv;
    }

    private synchronized void handle(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String path = ex.getRequestURI().getRawPath();
        String query = ex.getRequestURI().getRawQuery();
        String in = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        calls.add(method + " " + path);
        authHeaders.add(ex.getRequestHeaders().getFirst("Authorization"));
        String out;
        int status = 200;
        if (method.equals("GET") && path.equals("/wiki/api/v2/spaces")) {
            out = query.contains("keys=KAAS") ? "{\"results\":[{\"id\":\"42\",\"key\":\"KAAS\"}]}" : "{\"results\":[]}";
        } else if (method.equals("GET") && path.equals("/wiki/api/v2/pages")) {
            out = pageId == null ? "{\"results\":[]}" : "{\"results\":[" + page() + "]}";
        } else if (method.equals("POST") && path.equals("/wiki/api/v2/pages")) {
            JsonNode b = JSON.readTree(in);
            pageId = "1001";
            pageVersion = 1;
            pageBody = b.path("body").path("value").asText();
            out = page();
        } else if (method.equals("PUT") && path.equals("/wiki/api/v2/pages/" + pageId)) {
            JsonNode b = JSON.readTree(in);
            assertEquals(pageVersion + 1, b.path("version").path("number").asInt());
            pageVersion++;
            pageBody = b.path("body").path("value").asText();
            out = page();
        } else if (method.equals("GET") && path.endsWith("/properties")) {
            out = hashValue == null ? "{\"results\":[]}"
                    : "{\"results\":[{\"id\":\"77\",\"key\":\"castle-topology-hash\",\"value\":\"" + hashValue
                            + "\",\"version\":{\"number\":" + hashVersion + "}}]}";
        } else if (method.equals("POST") && path.endsWith("/properties")) {
            hashValue = JSON.readTree(in).path("value").asText();
            hashVersion = 1;
            out = "{}";
        } else if (method.equals("PUT") && path.endsWith("/properties/77")) {
            JsonNode b = JSON.readTree(in);
            assertEquals(hashVersion + 1, b.path("version").path("number").asInt());
            hashValue = b.path("value").asText();
            hashVersion++;
            out = "{}";
        } else if (method.equals("PUT") && path.equals("/wiki/rest/api/content/" + pageId + "/child/attachment")) {
            assertEquals("no-check", ex.getRequestHeaders().getFirst("X-Atlassian-Token"));
            attachments.add(in);
            out = "{\"results\":[]}";
        } else {
            status = 404;
            out = "{\"message\":\"not found\"}";
        }
        byte[] b = out.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(status, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    private String page() {
        return "{\"id\":\"" + pageId + "\",\"title\":\"Kafka topology\",\"version\":{\"number\":" + pageVersion + "}}";
    }

    private static Topology topology(String consumerGroup) {
        return new Topology(Topology.FORMAT_VERSION, "prod",
                List.of(new Topology.Team("team-orders", "Orders"), new Topology.Team("team-warehouse", null)),
                List.of(new Topology.Service("orders-service", "1.0.0", "team-orders", "prod", Topology.Change.SAME),
                        new Topology.Service("warehouse-service", "1.2.0", "team-warehouse", "prod", Topology.Change.SAME)),
                List.of(new Topology.Topic("orders.created.v1", "team-orders", "internal", Map.of("partitions", 6),
                        List.of("OrderCreated"), false, Topology.Change.SAME)),
                List.of(new Topology.Link("orders-service", "orders.created.v1", Topology.Direction.PRODUCES,
                        "User:orders-service", null, 10, Topology.Change.SAME),
                        new Topology.Link("warehouse-service", "orders.created.v1", Topology.Direction.CONSUMES,
                                "User:warehouse-service", consumerGroup, null, Topology.Change.SAME)),
                null, List.of());
    }

    private static TopologyPublisher.Publication publication(String group) {
        return new TopologyPublisher.Publication("catalog", "mermaid", "flowchart LR\n  a-->b <x>", "Kafka topology", topology(group));
    }

    @Test
    void isFoundByName() {
        assertTrue(TopologyPublishers.byName("confluence").isPresent());
    }

    @Test
    void createsThePageThenLeavesItAloneWhenNothingChanged() throws Exception {
        ConfluencePublisher p = new ConfluencePublisher();
        TopologyPublisher.Result first = p.publish(publication("warehouse"), Map.of("space", "KAAS", "page", "Kafka topology"));
        assertTrue(first.changed());
        assertTrue(first.location().endsWith("/wiki/pages/viewpage.action?pageId=1001"), first.location());
        assertTrue(pageBody.contains("Do not edit this page"), pageBody);
        assertTrue(pageBody.contains("<![CDATA[flowchart LR\n  a-->b <x>]]>"), pageBody);
        assertTrue(pageBody.contains("<td>Orders</td>"), pageBody);
        assertTrue(pageBody.contains("warehouse-service (User:warehouse-service, group warehouse)"), pageBody);
        assertTrue(hashValue != null && hashValue.length() == 64);
        assertTrue(authHeaders.stream().allMatch(h -> h.equals("Basic bWVAZXhhbXBsZS5jb206c2VjcmV0")));

        calls.clear();
        TopologyPublisher.Result second = p.publish(publication("warehouse"), Map.of("space", "KAAS", "page", "Kafka topology"));
        assertFalse(second.changed());
        assertEquals(1, pageVersion);
        assertTrue(calls.stream().allMatch(c -> c.startsWith("GET ")), calls.toString());
    }

    @Test
    void updatesThePageWhenTheTopologyChanges() throws Exception {
        ConfluencePublisher p = new ConfluencePublisher();
        p.publish(publication("warehouse"), Map.of("space", "KAAS", "page", "Kafka topology"));
        String before = hashValue;
        TopologyPublisher.Result r = p.publish(publication("warehouse-v2"), Map.of("space", "KAAS", "page", "Kafka topology"));
        assertTrue(r.changed());
        assertEquals(2, pageVersion);
        assertEquals(2, hashVersion);
        assertFalse(before.equals(hashValue));
        assertTrue(pageBody.contains("group warehouse-v2"), pageBody);
    }

    @Test
    void attachesTheImageWhenAnImageCommandIsSet() throws Exception {
        ConfluencePublisher p = new ConfluencePublisher();
        TopologyPublisher.Result r = p.publish(publication("warehouse"),
                Map.of("space", "KAAS", "page", "Kafka topology", "image-command", FakeRenderer.command("copy")));
        assertTrue(r.changed());
        assertEquals(1, attachments.size());
        assertTrue(attachments.get(0).contains("filename=\"castle-topology.svg\""), attachments.get(0));
        assertTrue(attachments.get(0).contains("flowchart LR"), attachments.get(0));
        assertTrue(pageBody.contains("<ri:attachment ri:filename=\"castle-topology.svg\" />"), pageBody);
        assertTrue(pageBody.contains("ac:layout=\"full-width\" ac:width=\"1200\""), pageBody);
        assertTrue(pageBody.contains("ac:name=\"expand\""), pageBody);
        assertEquals(2, pageVersion);
    }

    @Test
    void aRendererThatNeverWritesTheSameBytesDoesNotCauseUpdates() throws Exception {
        // Writes a different image on every run, as some renderers do.
        Map<String, String> settings = Map.of("space", "KAAS", "page", "Kafka topology",
                "image-command", FakeRenderer.command("random"));
        ConfluencePublisher p = new ConfluencePublisher();
        assertTrue(p.publish(publication("warehouse"), settings).changed());
        TopologyPublisher.Result again = p.publish(publication("warehouse"), settings);
        assertFalse(again.changed(), again.message());
        assertEquals(1, attachments.size());
    }

    @Test
    void splitsTheImageCommandLikeAShellWouldForQuotes() {
        assertEquals(List.of("C:\\Program Files\\nodejs\\npx.cmd", "-y", "@mermaid-js/mermaid-cli", "-i", "{in}"),
                ConfluencePublisher.words("  \"C:\\Program Files\\nodejs\\npx.cmd\" -y  @mermaid-js/mermaid-cli -i {in} "));
        assertEquals(List.of("a", ""), ConfluencePublisher.words("a \"\""));
        assertThrows(IllegalArgumentException.class, () -> ConfluencePublisher.words("\"open"));
    }

    @Test
    void theImageCommandDoesNotSeeSecrets() {
        Map<String, String> env = new java.util.HashMap<>(Map.of("PATH", "/bin", "HOME", "/h", "CASTLE_CONFLUENCE_TOKEN", "x",
                "CASTLE_GITLAB_TOKEN", "x", "CI_JOB_TOKEN", "x", "GITHUB_TOKEN", "x", "NPM_CONFIG_REGISTRY", "r",
                "AWS_SECRET_ACCESS_KEY", "x", "DB_PASSWORD", "x"));
        ConfluencePublisher.scrub(env);
        assertEquals(Map.of("PATH", "/bin", "HOME", "/h", "NPM_CONFIG_REGISTRY", "r"), env);
    }

    @Test
    void explainsWhatIsMissing() {
        ConfluencePublisher p = new ConfluencePublisher();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> p.publish(publication("g"), Map.of("page", "x")));
        assertTrue(e.getMessage().contains("space"));
        ConfluencePublisher.env = Map.of("CASTLE_CONFLUENCE_URL", url)::get;
        e = assertThrows(IllegalArgumentException.class, () -> p.publish(publication("g"), Map.of("space", "KAAS")));
        assertTrue(e.getMessage().contains("CASTLE_CONFLUENCE_USER"));
        IOException io = assertThrows(IOException.class, () -> new ConfluenceApi(url, "u", "t").spaceId("NOPE"));
        assertTrue(io.getMessage().contains("NOPE"));
    }
}
