package io.github.gennady73.castle.catalog.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.github.gennady73.castle.catalog.Catalog;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CatalogBuildTest {

    private static final Path EXAMPLE = Path.of("..", "examples", "orders-warehouse");
    private static final String NOW = "2026-12-09T00:00:00Z";

    @TempDir
    Path dir;

    private HttpServer server;
    private final Map<String, String> seenHeaders = new ConcurrentHashMap<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String serve(Map<String, String> responses) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String key = ex.getRequestURI().toString();
            ex.getRequestHeaders().forEach((k, v) -> seenHeaders.put(k.toLowerCase(), v.get(0)));
            String body = responses.get(key);
            byte[] bytes = (body == null ? "[]" : body).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(body == null && !key.contains("page=2") ? 404 : 200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void write(String name, String content) throws IOException {
        Path p = dir.resolve(name);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content);
    }

    private Catalog build(String config) throws Exception {
        write("catalog-sources.yaml", config);
        return CatalogSourcesConfig.load(dir.resolve("catalog-sources.yaml"), Map.of("T", "secret")::get).build(NOW);
    }

    private void teams() throws IOException {
        write("teams.yaml", """
                teams:
                  - id: team-orders
                    prefixes: [orders.]
                    group: acme/teams/orders
                  - id: team-warehouse
                    prefixes: [warehouse.]
                    group: warehouse
                    members: [static-wen]
                """);
    }

    @Test
    void theExampleCatalogIsReproducibleFromItsSources() throws Exception {
        Catalog built = CatalogSourcesConfig.load(EXAMPLE.resolve("platform/catalog-sources.yaml"), k -> null).build(NOW);
        Catalog committed = Catalog.fromJson(Files.readString(EXAMPLE.resolve("catalog.json")));
        assertEquals(committed.contentHash(), built.contentHash());
        assertEquals("team-orders", built.topic("orders.order-created.v1").orElseThrow().owner());
    }

    @Test
    void readsKafkaTopicsAndIgnoresOtherResources() throws Exception {
        teams();
        write("gitops/prod/topics.yaml", """
                apiVersion: kafka.strimzi.io/v1beta2
                kind: KafkaTopic
                metadata:
                  name: orders-created
                  labels: { castle.io/owner: team-orders, castle.io/classification: internal }
                spec: { topicName: orders.order-created.v1, partitions: 12 }
                ---
                apiVersion: kafka.strimzi.io/v1beta2
                kind: KafkaUser
                metadata: { name: someone }
                ---
                kind: KafkaTopic
                metadata: { name: warehouse.unowned.v1 }
                spec: { partitions: 3 }
                """);
        write("gitops/prod/notes.txt", "not yaml at all: [");
        Catalog c = build("""
                teams: { file: teams.yaml }
                topics: { strimzi: { paths: [gitops/prod] } }
                """);
        assertEquals(List.of("orders.order-created.v1", "warehouse.unowned.v1"),
                c.topics().stream().map(Catalog.Topic::name).toList());
        assertEquals("internal", c.topic("orders.order-created.v1").orElseThrow().classification());
        assertTrue(c.warnings().stream().anyMatch(w -> w.contains("warehouse.unowned.v1") && w.contains("castle.io/owner")));
        assertTrue(c.warnings().stream().anyMatch(w -> w.contains("team-orders") && w.contains("no members")));
    }

    @Test
    void contentHashIgnoresBuildTimeAndOrder() throws Exception {
        teams();
        Catalog a = build("teams: { file: teams.yaml }\n");
        Catalog b = CatalogSourcesConfig.load(dir.resolve("catalog-sources.yaml"), k -> null).build("2027-01-01T00:00:00Z");
        assertEquals(a.contentHash(), b.contentHash());
        assertNotEquals(a.generatedAt(), b.generatedAt());
    }

    @Test
    void gitLabMembersComeFromGroupsWithInheritedAndOnlyActiveUsers() throws Exception {
        teams();
        String url = serve(Map.of(
                "/api/v4/groups/acme%2Fteams%2Forders/members/all?per_page=100&page=1",
                "[{\"username\":\"olivia\",\"state\":\"active\"},{\"username\":\"gone\",\"state\":\"blocked\"}]",
                "/api/v4/groups/warehouse/members/all?per_page=100&page=1", "[{\"username\":\"wen\"}]"));
        Catalog c = build("teams: { file: teams.yaml }\nmembers: { gitlab: { url: '" + url + "', tokenEnv: T } }\n");
        assertEquals(List.of("olivia"), c.team("team-orders").orElseThrow().members());
        assertEquals(List.of("static-wen", "wen"), c.team("team-warehouse").orElseThrow().members());
        assertEquals("secret", seenHeaders.get("private-token"));
    }

    @Test
    void gitHubMembersComeFromTeams() throws Exception {
        teams();
        String url = serve(Map.of(
                "/orgs/acme/teams/acme/teams/orders/members?per_page=100&page=1", "[{\"login\":\"olivia\"}]",
                "/orgs/acme/teams/warehouse/members?per_page=100&page=1", "[{\"login\":\"wen\"}]"));
        Catalog c = build("teams: { file: teams.yaml }\nmembers: { github: { api: '" + url + "', org: acme, tokenEnv: T } }\n");
        assertEquals(List.of("static-wen", "wen"), c.team("team-warehouse").orElseThrow().members());
        assertEquals("Bearer secret", seenHeaders.get("authorization"));
    }

    @Test
    void subjectsComeFromTheRegistry() throws Exception {
        teams();
        String url = serve(Map.of("/apis/ccompat/v7/subjects", "[\"b-value\",\"a-value\"]"));
        Catalog c = build("teams: { file: teams.yaml }\nsubjects: { registry: { url: '" + url + "/apis/ccompat/v7' } }\n");
        assertEquals(List.of("a-value", "b-value"), c.subjects());
    }

    @Test
    void registryErrorsNameTheSource() throws Exception {
        teams();
        String url = serve(Map.of());
        IOException e = assertThrows(IOException.class,
                () -> build("teams: { file: teams.yaml }\nsubjects: { registry: { url: '" + url + "/x' } }\n"));
        assertTrue(e.getMessage().startsWith("registry:"), e.getMessage());
    }

    @Test
    void missingTokenVariableIsAnError() throws Exception {
        teams();
        write("catalog-sources.yaml", "teams: { file: teams.yaml }\nmembers: { gitlab: { url: 'http://x', tokenEnv: NOPE } }\n");
        IOException e = assertThrows(IOException.class,
                () -> CatalogSourcesConfig.load(dir.resolve("catalog-sources.yaml"), k -> null));
        assertTrue(e.getMessage().contains("NOPE"));
    }

    @Test
    void breakGlassOverrideIsAppliedAndRecorded() throws Exception {
        teams();
        write("bg.yaml", """
                overrides:
                  - id: INC-1
                    reason: forge outage
                    approvedBy: platform-lead
                    expires: 2026-12-12
                    teams:
                      - { id: team-orders, prefixes: [orders.], members: [oncall] }
                    topics:
                      - { name: orders.hotfix.v1, owner: team-orders, partitions: 3 }
                """);
        Catalog c = build("teams: { file: teams.yaml }\nbreakGlass: { file: bg.yaml }\n");
        assertEquals(List.of("oncall"), c.team("team-orders").orElseThrow().members());
        assertTrue(c.topic("orders.hotfix.v1").isPresent());
        assertEquals(1, c.breakGlass().size());
        assertEquals(List.of("team:team-orders", "topic:orders.hotfix.v1"), c.breakGlass().get(0).affects());
    }

    @Test
    void expiredBreakGlassIsIgnoredWithAWarning() throws Exception {
        teams();
        write("bg.yaml", "overrides:\n  - { id: OLD, reason: r, approvedBy: a, expires: 2026-12-01, teams: [{ id: team-orders, members: [x] }] }\n");
        Catalog c = build("teams: { file: teams.yaml }\nbreakGlass: { file: bg.yaml }\n");
        assertTrue(c.breakGlass().isEmpty());
        assertTrue(c.warnings().stream().anyMatch(w -> w.contains("OLD") && w.contains("expired")));
    }

    @Test
    void breakGlassMustBeShortLivedAndJustified() throws Exception {
        teams();
        write("bg.yaml", "overrides:\n  - { id: LONG, reason: r, approvedBy: a, expires: 2027-06-01 }\n");
        assertThrows(IOException.class, () -> build("teams: { file: teams.yaml }\nbreakGlass: { file: bg.yaml }\n"));
        write("bg.yaml", "overrides:\n  - { id: NOREASON, approvedBy: a, expires: 2026-12-10 }\n");
        IOException e = assertThrows(IOException.class, () -> build("teams: { file: teams.yaml }\nbreakGlass: { file: bg.yaml }\n"));
        assertTrue(e.getMessage().contains("reason"));
    }

    @Test
    void topicsComeFromTheGitOpsFolderOfEveryProjectInAGitLabGroup() throws Exception {
        teams();
        String topic = """
                kind: KafkaTopic
                metadata:
                  name: orders.order-created.v1
                  labels: { castle.io/owner: team-orders, castle.io/classification: internal }
                spec: { partitions: 6 }
                """;
        String p = "/api/v4/projects/";
        String url = serve(Map.of(
                "/api/v4/groups/kaas%2Fservices/projects?include_subgroups=true&archived=false&order_by=path&sort=asc"
                        + "&per_page=100&page=1",
                "[{\"path_with_namespace\":\"kaas/services/orders\",\"default_branch\":\"main\"},"
                        + "{\"path_with_namespace\":\"kaas/services/docs\",\"default_branch\":\"main\"}]",
                p + "kaas%2Fwarehouse", "{\"path_with_namespace\":\"kaas/warehouse\",\"default_branch\":\"trunk\"}",
                p + "kaas%2Fservices%2Forders/repository/tree?path=gitops%2Fprod&ref=main&recursive=true&per_page=100&page=1",
                "[{\"type\":\"tree\",\"path\":\"gitops/prod/strimzi\"},"
                        + "{\"type\":\"blob\",\"path\":\"gitops/prod/strimzi/orders.yaml\"},"
                        + "{\"type\":\"blob\",\"path\":\"gitops/prod/README.md\"}]",
                p + "kaas%2Fservices%2Forders/repository/files/gitops%2Fprod%2Fstrimzi%2Forders.yaml/raw?ref=main", topic,
                p + "kaas%2Fwarehouse/repository/tree?path=gitops%2Fprod&ref=trunk&recursive=true&per_page=100&page=1",
                "[{\"type\":\"blob\",\"path\":\"gitops/prod/w.yml\"}]",
                p + "kaas%2Fwarehouse/repository/files/gitops%2Fprod%2Fw.yml/raw?ref=trunk",
                "kind: KafkaTopic\nmetadata: { name: warehouse.stock.v1, labels: { castle.io/owner: team-warehouse } }\n"));
        // kaas/services/docs has no gitops/prod: the fake answers 404 and the project is skipped.
        Catalog c = build("teams: { file: teams.yaml }\ntopics: { strimzi: { gitlab: { url: '" + url
                + "', tokenEnv: T, group: kaas/services, projects: [kaas/warehouse], path: gitops/prod } } }\n");
        assertEquals(List.of("orders.order-created.v1", "warehouse.stock.v1"),
                c.topics().stream().map(Catalog.Topic::name).toList());
        assertEquals("team-warehouse", c.topic("warehouse.stock.v1").orElseThrow().owner());
        assertEquals("secret", seenHeaders.get("private-token"));
    }

    @Test
    void gitLabTopicsNeedAGroupOrProjects() throws Exception {
        teams();
        write("catalog-sources.yaml", "teams: { file: teams.yaml }\n"
                + "topics: { strimzi: { gitlab: { url: 'http://x', path: gitops/prod } } }\n");
        IOException e = assertThrows(IOException.class,
                () -> CatalogSourcesConfig.load(dir.resolve("catalog-sources.yaml"), k -> null));
        assertTrue(e.getMessage().contains("group or projects"), e.getMessage());
    }

    @Test
    void peakRateComesFromTheGeneratorsAnnotation() throws Exception {
        teams();
        write("gitops/prod/t.yaml", """
                kind: KafkaTopic
                metadata:
                  name: orders.order-created.v1
                  labels: { castle.io/owner: team-orders }
                  annotations: { castle.io/peak-bytes-per-second: '614400' }
                ---
                kind: KafkaTopic
                metadata:
                  name: orders.bad.v1
                  labels: { castle.io/owner: team-orders }
                  annotations: { castle.io/peak-bytes-per-second: 'lots' }
                """);
        Catalog c = build("teams: { file: teams.yaml }\ntopics: { strimzi: { paths: [gitops/prod] } }\n");
        assertEquals(614400L, c.topic("orders.order-created.v1").orElseThrow().peakBytesPerSecond());
        assertEquals(null, c.topic("orders.bad.v1").orElseThrow().peakBytesPerSecond());
        assertTrue(c.warnings().stream().anyMatch(w -> w.contains("orders.bad.v1") && w.contains("whole number")));
    }
}
