package io.github.gennady73.castle.discover;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.policy.Profile;
import io.github.gennady73.castle.policy.Verdict;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class DraftModelGeneratorTest {

    private static final Path EX = Path.of("..", "examples", "orders-warehouse");

    /** A staging cluster where warehouse-service reads orders and writes stock reservations. */
    static final ClusterView STAGING = new ClusterView() {
        @Override
        public List<TopicInfo> topics() {
            return List.of(
                    new TopicInfo("orders.order-created.v1", 6, 3, Map.of()),
                    new TopicInfo("warehouse.stock-reserved.v1", 6, 3, Map.of("retention.ms", "604800000")),
                    new TopicInfo("warehouse.audit.v1", 1, 3, Map.of("cleanup.policy", "compact")),
                    new TopicInfo("payments.settled.v1", 3, 3, Map.of()));
        }

        @Override
        public List<AclInfo> acls() {
            return List.of(
                    new AclInfo("User:warehouse-service", "TOPIC", "LITERAL", "orders.order-created.v1", "READ", "ALLOW"),
                    new AclInfo("User:warehouse-service", "TOPIC", "PREFIXED", "warehouse.", "WRITE", "ALLOW"),
                    new AclInfo("User:warehouse-service", "GROUP", "LITERAL", "warehouse", "READ", "ALLOW"),
                    new AclInfo("User:payments-service", "TOPIC", "LITERAL", "payments.settled.v1", "WRITE", "ALLOW"));
        }

        @Override
        public List<String> warnings() {
            return List.of();
        }
    };

    static final RegistryView REGISTRY = new RegistryView() {
        @Override
        public List<String> subjects() {
            return List.of("orders.order-created.v1-value", "warehouse.stock-reserved.v1-value");
        }

        @Override
        public Optional<String> latestSchemaType(String subject) {
            return Optional.of(subject.startsWith("orders") ? "AVRO" : "JSON");
        }

        @Override
        public String latestSchemaUrl(String subject) {
            return "http://registry:8081/subjects/" + subject + "/versions/latest/schema";
        }
    };

    private static DraftModelGenerator.Request request(String env) {
        return new DraftModelGenerator.Request("warehouse-service", "User:warehouse-service", env, "prod",
                List.of(), List.of());
    }

    @Test
    void draftsTopicsFromTheServicesAcls() throws Exception {
        DraftModelGenerator.Draft d = DraftModelGenerator.generate(request("staging"), STAGING, REGISTRY);
        String y = d.yaml();
        assertEquals(3, d.channels());
        assertEquals(3, d.operations());
        assertTrue(y.contains("address: orders.order-created.v1"), y);
        assertFalse(y.contains("payments.settled.v1"), "another service's topic leaked in:\n" + y);
        assertTrue(y.contains("consumeOrdersOrderCreatedV1:"), y);
        assertTrue(y.contains("publishWarehouseStockReservedV1:"), y);
        assertTrue(y.contains("retention.ms: 604800000"), y);
        assertTrue(y.contains("cleanup.policy: compact"), y);
        assertTrue(y.contains("schemaFormat: application/schema+json;version=draft-07"), y);
        assertTrue(y.contains("# TODO payload: no subject 'warehouse.audit.v1-value'"), y);
        assertTrue(y.contains("principal: warehouse-service"), y);
        assertTrue(d.warnings().stream().anyMatch(w -> w.contains("prefixed ACL 'warehouse.' matched 2")), d.warnings().toString());
    }

    @Test
    void draftParsesButFailsTheCheckUntilPeopleFillItIn() throws Exception {
        String y = DraftModelGenerator.generate(request("staging"), STAGING, REGISTRY).yaml();
        Profile profile = Profile.fromYaml(Files.readString(EX.resolve("profile.yaml")));
        Catalog catalog = Catalog.fromJson(Files.readString(EX.resolve("catalog.json")));
        Castle castle = new Castle();

        Verdict draft = castle.check("draft.yaml", y, profile, catalog);
        assertEquals(Verdict.Outcome.FAIL, draft.verdict());
        assertEquals(Verdict.Status.PASS, status(draft, "model-valid"), draft.allFindings().toString());
        assertEquals(Verdict.Status.FAIL, status(draft, "owner-exists"));
        assertEquals(Verdict.Status.FAIL, status(draft, "purpose-and-schema"));

        // A person keeps only the topics the service needs and fills in the TODOs.
        String completed = y
                .replace("  # TODO x-castle-owner: the team that owns this service", "  x-castle-owner: team-warehouse")
                .replace("    # TODO x-castle-purpose: what one event on this topic means",
                        "    x-castle-purpose: One event per order whose stock was reserved.")
                .replace("    # TODO x-castle-classification: public, internal, sensitive or secret",
                        "    x-castle-classification: internal")
                .replace("    # TODO x-castle-rates: { messagesPerSecond: ..., avgMessageBytes: ..., peakFactor: ... }",
                        "    x-castle-rates: { messagesPerSecond: 50, avgMessageBytes: 512, peakFactor: 2 }");
        completed = dropChannel(completed, "warehouseAuditV1");
        Verdict filled = castle.check("draft.yaml", completed, profile, catalog);
        assertEquals(Verdict.Status.PASS, status(filled, "owner-exists"), filled.allFindings() + "\n" + completed);
        assertEquals(Verdict.Status.PASS, status(filled, "purpose-and-schema"), filled.allFindings() + "\n" + completed);
        assertFalse(filled.verdict() == Verdict.Outcome.FAIL, filled.allFindings() + "\n" + completed);
    }

    @Test
    void refusesProductionClusters() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> DraftModelGenerator.generate(request("Prod"), STAGING, REGISTRY));
        assertTrue(e.getMessage().contains("not 'Prod'"));
    }

    @Test
    void namedTopicsWorkWithoutAnAuthorizer() throws Exception {
        ClusterView noAcls = new ClusterView() {
            @Override
            public List<TopicInfo> topics() throws Exception {
                return STAGING.topics();
            }

            @Override
            public List<AclInfo> acls() {
                return List.of();
            }

            @Override
            public List<String> warnings() {
                return List.of("The cluster has no authorizer");
            }
        };
        DraftModelGenerator.Request req = new DraftModelGenerator.Request("svc", "User:svc", "dev", "prod",
                List.of("warehouse.stock-reserved.v1", "no.such.topic"), List.of("orders.order-created.v1"));
        DraftModelGenerator.Draft d = DraftModelGenerator.generate(req, noAcls, RegistryView.NONE);
        assertEquals(2, d.channels());
        assertTrue(d.warnings().stream().anyMatch(w -> w.contains("no.such.topic")), d.warnings().toString());
        assertTrue(d.warnings().contains("The cluster has no authorizer"));
    }

    @Test
    void quotesScalarsYamlWouldMisread() {
        assertEquals("orders.v1", DraftModelGenerator.scalar("orders.v1"));
        assertEquals("'true'", DraftModelGenerator.scalar("true"));
        assertEquals("'123'", DraftModelGenerator.scalar("123"));
        assertEquals("'a b'", DraftModelGenerator.scalar("a b"));
    }

    private static Verdict.Status status(Verdict v, String control) {
        return v.controls().stream().filter(c -> c.id().equals(control)).findFirst().orElseThrow().status();
    }

    /** Removes a channel block and the operations that use it. */
    private static String dropChannel(String yaml, String id) {
        StringBuilder out = new StringBuilder();
        boolean skipping = false;
        for (String line : yaml.split("\n", -1)) {
            boolean top2 = line.startsWith("  ") && !line.startsWith("   ");
            if (top2) {
                skipping = line.equals("  " + id + ":") || line.toLowerCase().endsWith(id.toLowerCase() + ":");
            } else if (!line.startsWith(" ")) {
                skipping = false;
            }
            if (!skipping) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }
}
