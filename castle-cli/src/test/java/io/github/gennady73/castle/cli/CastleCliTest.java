package io.github.gennady73.castle.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CastleCliTest {

    private static final Path EX = Path.of("..", "examples", "orders-warehouse");

    private final StringWriter out = new StringWriter();
    private final StringWriter err = new StringWriter();

    private static String ex(String name) {
        return EX.resolve(name).toString();
    }

    /** Runs the CLI with captured output, so the build log stays clean. */
    private int run(String... args) {
        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        return CastleCli.run(new PrintWriter(out, true), new PrintWriter(err, true), args);
    }

    @Test
    void exitCodesFollowTheVerdict(@TempDir Path tmp) throws IOException {
        Path verdict = tmp.resolve("verdict.json");
        assertEquals(CastleCli.EXIT_NEEDS_APPROVAL, run("check", ex("warehouse-service.asyncapi.yaml"),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"), "--out", verdict.toString()));
        assertTrue(out.toString().startsWith("NEEDS_APPROVAL  level 3"), out.toString());
        assertTrue(Files.readString(verdict).contains("\"requiredApprovals\""));

        assertEquals(CastleCli.EXIT_PASS, run("check", ex("orders-service.asyncapi.yaml"),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json")));

        assertEquals(CastleCli.EXIT_NEEDS_APPROVAL, run("approvals", "--verdict", verdict.toString(),
                "--approvals", ex("approvals-teammate-only.json"), "--catalog", ex("catalog.json")));
        assertTrue(out.toString().contains("requester's own approval does not count"));
        assertEquals(CastleCli.EXIT_PASS, run("approvals", "--verdict", verdict.toString(),
                "--approvals", ex("approvals-owner.json"), "--catalog", ex("catalog.json")));
        assertTrue(out.toString().contains("approved by olivia"));
    }

    @Test
    void failingModelExitsOneAndNamesTheLine(@TempDir Path tmp) throws IOException {
        Path model = tmp.resolve("bad.yaml");
        Files.writeString(model, Files.readString(EX.resolve("warehouse-service.asyncapi.yaml"))
                .replace("team-warehouse", "team-nobody"));
        assertEquals(CastleCli.EXIT_FAIL, run("check", model.toString(),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json")));
        assertTrue(out.toString().contains("bad.yaml:7:19: Owner team 'team-nobody' does not exist"), out.toString());
    }

    @Test
    void markdownFormatIsAReadableReport() {
        assertEquals(CastleCli.EXIT_NEEDS_APPROVAL, run("check", ex("warehouse-service.asyncapi.yaml"),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"), "--format", "markdown"));
        String md = out.toString();
        assertTrue(md.startsWith("### Castle check: NEEDS_APPROVAL at level 3"), md);
        assertTrue(md.chars().allMatch(c -> c < 0x2000), "no icons or emoji in the report");
        assertTrue(md.contains("| `owner-exists` | ownership | 1 | PASS |"), md);
        assertTrue(md.contains("- [ ] **team-orders** (`owner-approves-access`)"), md);
    }

    @Test
    void catalogBuildWritesOnceThenReportsUnchanged(@TempDir Path tmp) {
        Path out = tmp.resolve("catalog.json");
        String[] args = {"catalog", "build", "--config", ex("platform/catalog-sources.yaml"), "--out", out.toString()};
        assertEquals(0, run(args));
        assertTrue(this.out.toString().startsWith("wrote"), this.out.toString());
        assertEquals(0, run(args));
        assertTrue(this.out.toString().startsWith("unchanged sha256:"), this.out.toString());
    }

    @Test
    void missingFileIsBadInput() {
        assertEquals(CastleCli.EXIT_USAGE, run("check", "does-not-exist.yaml"));
        assertTrue(err.toString().contains("Cannot read does-not-exist.yaml"));
        assertEquals("", out.toString());
    }

    @Test
    void otherCommandsRun() {
        assertEquals(0, run("hash", ex("orders-service.asyncapi.yaml")));
        assertTrue(out.toString().startsWith("sha256:"));
        assertEquals(0, run("diagram", ex("warehouse-service.asyncapi.yaml"), "--markdown"));
        assertTrue(out.toString().startsWith("```mermaid"));
        assertEquals(0, run("complete", ex("warehouse-service.asyncapi.yaml"), "--line", "6",
                "--column", "20", "--catalog", ex("catalog.json")));
    }

    @Test
    void discoverWritesADraftAndRefusesProduction(@TempDir Path tmp) throws IOException {
        var previous = DiscoverCommand.clusterFactory;
        DiscoverCommand.clusterFactory = props -> new io.github.gennady73.castle.discover.ClusterView() {
            @Override
            public java.util.List<TopicInfo> topics() {
                assertEquals("staging-kafka:9092", props.getProperty("bootstrap.servers"));
                return java.util.List.of(new TopicInfo("orders.order-created.v1", 6, 3, java.util.Map.of()),
                        new TopicInfo("warehouse.stock-reserved.v1", 6, 3, java.util.Map.of()));
            }

            @Override
            public java.util.List<AclInfo> acls() {
                return java.util.List.of(new AclInfo("User:warehouse-service", "TOPIC", "LITERAL",
                        "warehouse.stock-reserved.v1", "WRITE", "ALLOW"));
            }

            @Override
            public java.util.List<String> warnings() {
                return java.util.List.of();
            }
        };
        try {
            Path draft = tmp.resolve("draft.yaml");
            assertEquals(CastleCli.EXIT_PASS, run("discover", "--bootstrap", "staging-kafka:9092",
                    "--environment", "staging", "--principal", "User:warehouse-service",
                    "--consumes", "orders.order-created.v1", "--out", draft.toString()));
            assertTrue(out.toString().contains("2 topics, 2 operations"), out.toString());
            assertEquals(CastleCli.EXIT_FAIL, run("check", draft.toString(),
                    "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json")));
            assertTrue(out.toString().contains("x-castle-owner is missing"), out.toString());

            assertEquals(CastleCli.EXIT_USAGE, run("discover", "--bootstrap", "prod-kafka:9092",
                    "--environment", "prod", "--principal", "User:warehouse-service"));
            assertTrue(err.toString().contains("only dev or staging"), err.toString());
        } finally {
            DiscoverCommand.clusterFactory = previous;
        }
    }

    @Test
    void generateWritesStrimziResourcesAndRefusesAFailingModel(@TempDir Path tmp) throws IOException {
        Path dir = tmp.resolve("gitops");
        assertEquals(CastleCli.EXIT_PASS, run("generate", ex("warehouse-service.asyncapi.yaml"),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"), "--out", dir.toString()));
        assertTrue(Files.readString(dir.resolve("users/warehouse-service.yaml")).contains("kind: KafkaUser"));
        assertTrue(Files.exists(dir.resolve("topics/warehouse.stock-reserved.v1.yaml")));

        Path bad = tmp.resolve("bad.yaml");
        Files.writeString(bad, Files.readString(EX.resolve("warehouse-service.asyncapi.yaml"))
                .replace("team-warehouse", "team-nobody"));
        assertEquals(CastleCli.EXIT_FAIL, run("generate", bad.toString(),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json")));
        assertTrue(err.toString().contains("fails the check"), err.toString());

        assertEquals(CastleCli.EXIT_USAGE, run("generate", ex("warehouse-service.asyncapi.yaml"),
                "--profile", ex("profile.yaml"), "--target", "nope"));
    }

    @Test
    void generateCheckComparesWithTheCommittedFiles(@TempDir Path tmp) throws IOException {
        // The committed golden files are what a merge request would carry.
        assertEquals(CastleCli.EXIT_PASS, run("generate", ex("warehouse-service.asyncapi.yaml"), "--profile", ex("profile.yaml"),
                "--catalog", ex("catalog.json"), "--out", ex("generated/strimzi"), "--check"));
        assertTrue(out.toString().contains("match"), out.toString());

        Path dir = tmp.resolve("gitops");
        run("generate", ex("warehouse-service.asyncapi.yaml"), "--profile", ex("profile.yaml"),
                "--catalog", ex("catalog.json"), "--out", dir.toString());
        Path topic = dir.resolve("topics/warehouse.stock-reserved.v1.yaml");
        Files.writeString(topic, Files.readString(topic).replace("partitions: 6", "partitions: 7"));
        Files.delete(dir.resolve("users/warehouse-service.yaml"));
        out.getBuffer().setLength(0);
        assertEquals(CastleCli.EXIT_FAIL, run("generate", ex("warehouse-service.asyncapi.yaml"), "--profile", ex("profile.yaml"),
                "--catalog", ex("catalog.json"), "--out", dir.toString(), "--check"));
        String o = out.toString();
        assertTrue(o.contains("differs: ") && o.contains("committed:   partitions: 7"), o);
        assertTrue(o.contains("missing: ") && o.contains("2 of 2 generated files are out of date"), o);

        assertEquals(CastleCli.EXIT_USAGE, run("generate", ex("warehouse-service.asyncapi.yaml"),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"), "--check"));
    }

    @Test
    void generateCheckFindsFilesLeftBehindByARemovedTopic(@TempDir Path tmp) throws Exception {
        Path dir = tmp.resolve("gitops");
        run("generate", ex("orders-service.asyncapi.yaml"), "--profile", ex("profile.yaml"),
                "--catalog", ex("catalog.json"), "--out", dir.toString());
        // The topic moves to a new name; the old KafkaTopic file stays in Git.
        Path now = tmp.resolve("orders-service.asyncapi.yaml");
        Files.writeString(now, Files.readString(Path.of(ex("orders-service.asyncapi.yaml")))
                .replace("orderCreated", "orderCancelled").replace("orders.order-created.v1", "orders.order-cancelled.v1"));
        copySchemas(tmp);
        run("generate", now.toString(), "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"),
                "--out", dir.toString());
        out.getBuffer().setLength(0);
        assertEquals(CastleCli.EXIT_PASS, run("generate", now.toString(), "--profile", ex("profile.yaml"),
                "--catalog", ex("catalog.json"), "--out", dir.toString(), "--check"), out.toString());

        out.getBuffer().setLength(0);
        assertEquals(CastleCli.EXIT_FAIL, run("generate", now.toString(), "--profile", ex("profile.yaml"),
                "--catalog", ex("catalog.json"), "--out", dir.toString(), "--check",
                "--base", ex("orders-service.asyncapi.yaml")));
        assertTrue(out.toString().contains("left behind: ") && out.toString().contains("orders.order-created.v1.yaml"),
                out.toString());

        Files.delete(dir.resolve("topics/orders.order-created.v1.yaml"));
        out.getBuffer().setLength(0);
        assertEquals(CastleCli.EXIT_PASS, run("generate", now.toString(), "--profile", ex("profile.yaml"),
                "--catalog", ex("catalog.json"), "--out", dir.toString(), "--check",
                "--base", ex("orders-service.asyncapi.yaml")), out.toString());
        // A new model has no base file: nothing to compare.
        assertEquals(CastleCli.EXIT_PASS, run("generate", now.toString(), "--profile", ex("profile.yaml"),
                "--catalog", ex("catalog.json"), "--out", dir.toString(), "--check",
                "--base", tmp.resolve("missing.yaml").toString()));
    }

    private static void copySchemas(Path tmp) throws IOException {
        Files.createDirectories(tmp.resolve("schemas"));
        try (var files = Files.list(Path.of(ex("schemas")))) {
            for (Path f : files.toList()) {
                Files.copy(f, tmp.resolve("schemas").resolve(f.getFileName()));
            }
        }
    }

    @Test
    void checkWithBaseAndReadersAsksTheReadingTeam(@TempDir Path tmp) throws Exception {
        Path now = tmp.resolve("orders-service.asyncapi.yaml");
        Files.writeString(now, Files.readString(Path.of(ex("orders-service.asyncapi.yaml")))
                .replace("orderCreated", "orderCancelled").replace("orders.order-created.v1", "orders.order-cancelled.v1"));
        copySchemas(tmp);
        out.getBuffer().setLength(0);
        assertEquals(3, run("check", now.toString(), "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"),
                "--offline", "--base", ex("orders-service.asyncapi.yaml"), "--readers", ex("")));
        assertTrue(out.toString().contains("readers-approve-removal") && out.toString().contains("team-warehouse"),
                out.toString());
    }

    @Test
    void checkAndGenerateRefuseAPartitionCountBelowTheCurrentOne(@TempDir Path tmp) throws Exception {
        Path now = tmp.resolve("orders-service.asyncapi.yaml");
        // No count in the model: the profile's Strimzi default (3) would apply to a topic that has 12.
        Files.writeString(now, Files.readString(Path.of(ex("orders-service.asyncapi.yaml")))
                .replace("        partitions: 12\n", ""));
        copySchemas(tmp);
        out.getBuffer().setLength(0);
        assertEquals(1, run("check", now.toString(), "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"),
                "--offline"));
        assertTrue(out.toString().contains("has 12 partitions and the model asks for 3"), out.toString());
        assertEquals(1, run("generate", now.toString(), "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"),
                "--target", "strimzi", "--out", tmp.resolve("out").toString()));
        assertTrue(Files.notExists(tmp.resolve("out")));
    }

    @Test
    void checkRefusesSeveralEventTypesThatGenerateWouldRefuse(@TempDir Path tmp) throws Exception {
        Path now = tmp.resolve("orders-service.asyncapi.yaml");
        String orders = Files.readString(Path.of(ex("orders-service.asyncapi.yaml")));
        Files.writeString(now, orders.replace("\noperations:",
                "\n      orderCancelled:\n        payload: { type: object }\noperations:"));
        copySchemas(tmp);
        out.getBuffer().setLength(0);
        assertEquals(1, run("check", now.toString(), "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"),
                "--offline"));
        assertTrue(out.toString().contains("holds one schema"), out.toString());
    }

    @Test
    void gitlabGateReadsApprovalsAndPostsANote(@TempDir Path tmp) throws Exception {
        Path verdict = tmp.resolve("verdict.json");
        run("check", ex("warehouse-service.asyncapi.yaml"), "--profile", ex("profile.yaml"),
                "--catalog", ex("catalog.json"), "--out", verdict.toString());
        String p = "/api/v4/projects/42";
        java.util.Map<String, String> routes = java.util.Map.of(
                p + "/merge_requests/7", "{\"iid\":7,\"author\":{\"username\":\"wen\"},\"sha\":\"abc\"}",
                p + "/repository/commits/abc", "{\"committed_date\":\"2026-12-09T09:00:00Z\"}",
                p + "/merge_requests/7/approvals",
                "{\"approved_by\":[{\"user\":{\"username\":\"olivia\"},\"approved_at\":\"2026-12-09T09:10:00Z\"}]}",
                p + "/merge_requests/7/notes", "[]",
                p + "/merge_requests/7/versions",
                "[{\"head_commit_sha\":\"abc\",\"created_at\":\"2026-12-09T09:00:05Z\"}]");
        java.util.List<String> writes = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = ex.getRequestMethod().equals("GET") ? routes.getOrDefault(ex.getRequestURI().getRawPath(), "[]") : "{}";
            if (!ex.getRequestMethod().equals("GET")) {
                writes.add(ex.getRequestMethod() + " " + ex.getRequestURI().getRawPath());
            }
            byte[] b = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        var previous = GitLabCommand.env;
        java.util.Map<String, String> env = java.util.Map.of(
                "CI_API_V4_URL", "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v4",
                "CI_PROJECT_ID", "42", "CI_MERGE_REQUEST_IID", "7", "CASTLE_GITLAB_TOKEN", "t");
        GitLabCommand.env = env::get;
        try {
            assertEquals(CastleCli.EXIT_PASS, run("gitlab", "gate", "--verdict", verdict.toString(),
                    "--catalog", ex("catalog.json")));
            assertTrue(out.toString().startsWith("### Castle approvals: MERGEABLE"), out.toString());
            assertEquals(java.util.List.of("POST " + p + "/merge_requests/7/notes"), writes);

            GitLabCommand.env = k -> k.equals("CASTLE_GITLAB_TOKEN") ? null : env.get(k);
            assertEquals(CastleCli.EXIT_USAGE, run("gitlab", "gate", "--verdict", verdict.toString()));
            assertTrue(err.toString().contains("No GitLab token"), err.toString());
        } finally {
            GitLabCommand.env = previous;
            server.stop(0);
        }
    }

    @Test
    void githubGateTakesThePullRequestFromTheEvent(@TempDir Path tmp) throws Exception {
        Path verdict = tmp.resolve("verdict.json");
        run("check", ex("warehouse-service.asyncapi.yaml"), "--profile", ex("profile.yaml"),
                "--catalog", ex("catalog.json"), "--out", verdict.toString());
        Path event = tmp.resolve("event.json");
        Files.writeString(event, "{\"action\":\"submitted\",\"pull_request\":{\"number\":12}}");
        String r = "/repos/acme/warehouse";
        java.util.Map<String, String> routes = java.util.Map.of(
                r + "/pulls/12", "{\"number\":12,\"user\":{\"login\":\"wen\"},\"head\":{\"sha\":\"h\"}}",
                r + "/pulls/12/reviews", "[{\"user\":{\"login\":\"will\"},\"state\":\"APPROVED\",\"commit_id\":\"h\"}]");
        java.util.List<String> writes = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = ex.getRequestMethod().equals("GET") ? routes.getOrDefault(ex.getRequestURI().getRawPath(), "[]") : "{}";
            if (!ex.getRequestMethod().equals("GET")) {
                writes.add(ex.getRequestMethod() + " " + ex.getRequestURI().getRawPath());
            }
            byte[] b = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        var previous = GitHubCommand.env;
        GitHubCommand.env = java.util.Map.of(
                "GITHUB_API_URL", "http://127.0.0.1:" + server.getAddress().getPort(),
                "GITHUB_REPOSITORY", "acme/warehouse", "GITHUB_EVENT_PATH", event.toString(),
                "GITHUB_TOKEN", "t")::get;
        try {
            assertEquals(CastleCli.EXIT_NEEDS_APPROVAL, run("github", "gate", "--verdict", verdict.toString(),
                    "--catalog", ex("catalog.json")));
            assertTrue(out.toString().startsWith("### Castle approvals: WAITING"), out.toString());
            assertTrue(out.toString().contains("pull request review"), out.toString());
            assertEquals(java.util.List.of("POST " + r + "/issues/12/comments"), writes);
        } finally {
            GitHubCommand.env = previous;
            server.stop(0);
        }
    }

    @Test
    void checkAsksTheRegistryAndOfflineSkipsIt() throws IOException {
        java.util.List<String> paths = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            paths.add(ex.getRequestURI().getRawPath());
            byte[] b = "{\"is_compatible\":false,\"messages\":[\"currency has no default\"]}"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/apis/ccompat/v7";
            assertEquals(CastleCli.EXIT_FAIL, run("check", ex("orders-service.asyncapi.yaml"), "--profile", ex("profile.yaml"),
                    "--catalog", ex("catalog.json"), "--registry-url", url));
            assertTrue(out.toString().contains("x schema-compatible"), out.toString());
            assertTrue(out.toString().contains("currency has no default"), out.toString());
            assertEquals(java.util.List.of("/apis/ccompat/v7/compatibility/subjects/orders.order-created.v1-value/versions/latest"),
                    paths);

            assertEquals(CastleCli.EXIT_PASS, run("check", ex("orders-service.asyncapi.yaml"), "--profile", ex("profile.yaml"),
                    "--catalog", ex("catalog.json"), "--registry-url", url, "--offline"));
            assertEquals(1, paths.size());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void gitlabCommitWritesTheFileOnlyWhenItChanged(@TempDir Path tmp) throws Exception {
        Path file = tmp.resolve("catalog.json");
        java.nio.file.Files.writeString(file, "{\"v\":2}\n");
        String p = "/api/v4/projects/9";
        java.util.Map<String, String> routes = new java.util.concurrent.ConcurrentHashMap<>();
        java.util.List<String> writes = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(
                new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String key = ex.getRequestURI().getRawPath() + "?" + ex.getRequestURI().getRawQuery();
            String body;
            int status = 200;
            if (ex.getRequestMethod().equals("GET")) {
                body = routes.get(key);
                if (body == null) {
                    status = 404;
                    body = "{}";
                }
            } else {
                writes.add(ex.getRequestMethod() + " " + ex.getRequestURI().getRawPath() + " "
                        + new String(ex.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                body = "{\"id\":\"c0ffee\"}";
            }
            byte[] b = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        var previous = GitLabCommand.env;
        java.util.Map<String, String> env = java.util.Map.of(
                "CI_API_V4_URL", "http://127.0.0.1:" + server.getAddress().getPort() + "/api/v4",
                "CI_PROJECT_ID", "9", "CI_DEFAULT_BRANCH", "main", "CASTLE_CATALOG_TOKEN", "t");
        GitLabCommand.env = env::get;
        String fileRoute = p + "/repository/files/platform%2Fcatalog.json?ref=main";
        String[] args = {"gitlab", "commit", "--file", file.toString(), "--path", "platform/catalog.json",
                "--token-env", "CASTLE_CATALOG_TOKEN"};
        try {
            // Not on the branch yet: created.
            assertEquals(CastleCli.EXIT_PASS, run(args));
            assertTrue(out.toString().contains("committed platform/catalog.json to main: c0ffee"), out.toString());
            assertEquals(1, writes.size());
            assertTrue(writes.get(0).startsWith("POST " + p + "/repository/commits "), writes.get(0));
            assertTrue(writes.get(0).contains("\"action\":\"create\""), writes.get(0));

            // Same content on the branch: nothing is written.
            routes.put(fileRoute, "{\"content\":\"" + java.util.Base64.getEncoder().encodeToString(
                    "{\"v\":2}\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "\",\"last_commit_id\":\"aaa\"}");
            writes.clear();
            assertEquals(CastleCli.EXIT_PASS, run(args));
            assertTrue(out.toString().contains("unchanged platform/catalog.json on main"), out.toString());
            assertTrue(writes.isEmpty(), writes.toString());

            // Different content: updated, guarded by the commit it was read at.
            routes.put(fileRoute, "{\"content\":\"" + java.util.Base64.getEncoder().encodeToString(
                    "{\"v\":1}\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "\",\"last_commit_id\":\"aaa\"}");
            assertEquals(CastleCli.EXIT_PASS, run(args));
            assertEquals(1, writes.size());
            assertTrue(writes.get(0).contains("\"action\":\"update\"") && writes.get(0).contains("\"last_commit_id\":\"aaa\""),
                    writes.get(0));
        } finally {
            GitLabCommand.env = previous;
            server.stop(0);
        }
    }

    @Test
    void scanReportsDriftAndUnusedTopicsFromAFakeCluster() throws Exception {
        var fake = new io.github.gennady73.castle.discover.ClusterView() {
            @Override
            public java.util.List<TopicInfo> topics() {
                return java.util.List.of(new TopicInfo("orders.order-created.v1", 12, 3, java.util.Map.of()),
                        new TopicInfo("warehouse.stock-reserved.v1", 6, 3, java.util.Map.of()),
                        new TopicInfo("adhoc.test", 1, 1, java.util.Map.of()),
                        new TopicInfo("__consumer_offsets", 50, 3, java.util.Map.of()));
            }

            @Override
            public java.util.List<AclInfo> acls() {
                return java.util.List.of(new AclInfo("User:CN=orders-service", "TOPIC", "LITERAL", "orders.order-created.v1",
                        "WRITE", "ALLOW"), new AclInfo("User:stranger", "TOPIC", "LITERAL", "orders.order-created.v1", "READ", "ALLOW"));
            }

            @Override
            public java.util.Map<String, java.time.Instant> lastWrites(java.util.List<String> topics) {
                return java.util.Map.of("orders.order-created.v1", java.time.Instant.parse("2027-02-27T00:00:00Z"));
            }

            @Override
            public java.util.Set<String> consumedTopics() {
                return java.util.Set.of();
            }

            @Override
            public java.util.List<String> warnings() {
                return java.util.List.of();
            }
        };
        var previous = DiscoverCommand.clusterFactory;
        DiscoverCommand.clusterFactory = p -> fake;
        ScanCommand.Unused.now = java.time.Instant.parse("2027-03-01T00:00:00Z");
        try {
            String gitops = ex("generated/strimzi");
            assertEquals(CastleCli.EXIT_PASS, run("scan", "drift", "--bootstrap", "k:9092", "--gitops", gitops, "--name", "dev"));
            String o = out.toString();
            assertTrue(o.contains("- `adhoc.test`") && !o.contains("__consumer_offsets"), o);
            assertTrue(o.contains("`User:stranger`: READ on topic `orders.order-created.v1`"), o);
            assertTrue(!o.contains("orders-service`: WRITE"), o);

            assertEquals(CastleCli.EXIT_PASS, run("scan", "unused", "--bootstrap", "k:9092", "--gitops", gitops, "--name", "dev"));
            o = out.toString();
            assertTrue(o.contains("| `warehouse.stock-reserved.v1` | team-warehouse | never | 30 days |"), o);
            assertTrue(!o.contains("| `orders.order-created.v1`"), o);
        } finally {
            DiscoverCommand.clusterFactory = previous;
            ScanCommand.Unused.now = null;
        }
    }

    @Test
    void topologyJoinsModelsAndShowsApprovalState(@TempDir Path tmp) throws IOException {
        Path verdict = tmp.resolve("verdict.json");
        Path result = tmp.resolve("approvals.json");
        run("check", ex("warehouse-service.asyncapi.yaml"), "--profile", ex("profile.yaml"),
                "--catalog", ex("catalog.json"), "--out", verdict.toString());
        run("approvals", "--verdict", verdict.toString(), "--approvals", ex("approvals-teammate-only.json"),
                "--catalog", ex("catalog.json"), "--format", "json");
        Files.writeString(result, out.toString());

        assertEquals(CastleCli.EXIT_PASS, run("topology", ex("orders-service.asyncapi.yaml"),
                ex("warehouse-service.asyncapi.yaml"), "--catalog", ex("catalog.json"),
                "--approvals-result", result.toString(), "--markdown"));
        String d = out.toString();
        assertTrue(d.startsWith("```mermaid\nflowchart LR\n"), d);
        assertTrue(d.contains("Approvals: WAITING"), d);
        assertTrue(d.trim().endsWith("```"), d);

        Path json = tmp.resolve("topology.json");
        assertEquals(CastleCli.EXIT_PASS, run("topology", ex("orders-service.asyncapi.yaml"),
                "--format", "json", "--out", json.toString()));
        assertTrue(Files.readString(json).contains("\"formatVersion\" : 1"));

        assertEquals(CastleCli.EXIT_USAGE, run("topology", ex("orders-service.asyncapi.yaml"), "--format", "visio"));
        assertTrue(err.toString().contains("Known: mermaid, json"), err.toString());
    }

    @Test
    void topologyPublishesToTheProfileTargetsForTheScope(@TempDir Path tmp) throws IOException {
        Path out = tmp.resolve("site/topology.md");
        Path profile = tmp.resolve("profile.yaml");
        Files.writeString(profile, """
                diagram:
                  publish:
                    - { to: file, scope: catalog, format: json, path: "%s" }
                    - { to: mr-note, scope: change, view: decisions }
                """.formatted(out.toString().replace("\\", "/")));
        String[] catalogRun = {"topology", ex("orders-service.asyncapi.yaml"), ex("warehouse-service.asyncapi.yaml"),
                "--catalog", ex("catalog.json"), "--profile", profile.toString(), "--publish"};
        assertEquals(CastleCli.EXIT_PASS, run(catalogRun));
        assertTrue(Files.readString(out).contains("\"formatVersion\" : 1"));
        assertTrue(this.out.toString().contains("file: wrote "), this.out.toString());
        assertEquals(CastleCli.EXIT_PASS, run(catalogRun));
        assertTrue(this.out.toString().contains("file: unchanged: "), this.out.toString());

        var previousEnv = MergeRequestNotePublisher.env;
        var previousPoster = MergeRequestNotePublisher.poster;
        StringBuilder posted = new StringBuilder();
        try {
            MergeRequestNotePublisher.env = Map.of("CI_MERGE_REQUEST_IID", "7")::get;
            MergeRequestNotePublisher.poster = (forge, name, body, settings) -> {
                posted.append(forge).append('|').append(name).append('|').append(body);
                return new io.github.gennady73.castle.topology.publish.TopologyPublisher.Result("merge request !7", true, "posted");
            };
            assertEquals(CastleCli.EXIT_PASS, run("topology", ex("warehouse-service.asyncapi.yaml"),
                    "--base", ex("warehouse-service.base.asyncapi.yaml"), "--catalog", ex("catalog.json"),
                    "--profile", profile.toString(), "--publish"));
            assertTrue(posted.toString().startsWith("gitlab|topology|#### Topology: warehouse-service\n\n```mermaid\nflowchart LR"),
                    posted.toString());
            assertTrue(posted.toString().contains("p=6"), "decisions view from the profile");

            MergeRequestNotePublisher.env = Map.<String, String>of()::get;
            assertEquals(CastleCli.EXIT_PASS, run("topology", ex("warehouse-service.asyncapi.yaml"),
                    "--profile", profile.toString(), "--publish", "--scope", "change"));
            assertTrue(this.out.toString().contains("skipped mr-note: not running for a merge request"), this.out.toString());
        } finally {
            MergeRequestNotePublisher.env = previousEnv;
            MergeRequestNotePublisher.poster = previousPoster;
        }

        Files.writeString(profile, "diagram:\n  publish:\n    - { to: visio-portal, scope: catalog }\n");
        assertEquals(CastleCli.EXIT_USAGE, run(catalogRun));
        // Plug-in publishers on the class path add to the list, so check only for the built-ins.
        assertTrue(err.toString().contains("no publisher named 'visio-portal'. Known: "), err.toString());
        assertTrue(err.toString().contains("file") && err.toString().contains("mr-note"), err.toString());
    }
}
