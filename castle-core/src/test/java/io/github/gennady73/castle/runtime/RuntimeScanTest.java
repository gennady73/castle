package io.github.gennady73.castle.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.recertify.Grant;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RuntimeScanTest {

    private static final Instant NOW = Instant.parse("2027-03-01T00:00:00Z");

    private static final List<RuntimeScan.GitTopic> GIT = List.of(
            new RuntimeScan.GitTopic("orders.created.v1", "team-orders", Map.of()),
            new RuntimeScan.GitTopic("orders.yearly-report.v1", "team-orders", Map.of(RuntimeScan.EXPECTED_EVERY_ANNOTATION, "P1Y")),
            new RuntimeScan.GitTopic("orders.trial.v1", "team-orders", Map.of()),
            new RuntimeScan.GitTopic("orders.never.v1", "team-orders", Map.of()),
            new RuntimeScan.GitTopic("orders.read.v1", "team-orders", Map.of()));

    private static final List<Grant> GRANTS = List.of(
            new Grant("warehouse-service", "team-warehouse", "topic", "orders.created.v1", "literal",
                    List.of("Read", "Describe"), "f"));

    @Test
    void driftFindsUndeclaredTopicsAndAclsButSkipsInternalTopicsAndDenies() {
        RuntimeScan.DriftReport r = RuntimeScan.drift(
                List.of("orders.created.v1", "__consumer_offsets", "_schemas", "strimzi-store-topic", "adhoc.test"),
                List.of(new RuntimeScan.ClusterAcl("User:CN=warehouse-service", "TOPIC", "LITERAL", "orders.created.v1", "READ", "ALLOW"),
                        new RuntimeScan.ClusterAcl("User:warehouse-service", "TOPIC", "LITERAL", "orders.created.v1", "WRITE", "ALLOW"),
                        new RuntimeScan.ClusterAcl("User:someone", "TOPIC", "PREFIXED", "orders.", "READ", "ALLOW"),
                        new RuntimeScan.ClusterAcl("User:someone", "TOPIC", "LITERAL", "x", "READ", "DENY")),
                GIT, GRANTS, List.of("__", "_", "strimzi-"));
        assertEquals(List.of("adhoc.test"), r.unmanagedTopics());
        assertEquals(List.of("READ", "WRITE"), r.unmanagedAcls().stream().map(RuntimeScan.ClusterAcl::operation).toList());
        String md = RuntimeScan.driftMarkdown(r, "kaas-dev");
        assertTrue(md.startsWith("<!-- castle-no-drift cluster=kaas-dev -->"), md);
        assertTrue(md.contains("- `adhoc.test`") && md.contains("`User:someone`: READ on topic `orders.` (prefixed)"), md);
        assertTrue(RuntimeScan.driftMarkdown(new RuntimeScan.DriftReport(List.of(), List.of()), "c")
                .contains("Every topic and ACL on the cluster is declared in Git."));
    }

    @Test
    void driftListsAclsInAFixedOrderWhateverTheClusterReturns() {
        List<RuntimeScan.ClusterAcl> acls = List.of(
                new RuntimeScan.ClusterAcl("User:b", "TOPIC", "LITERAL", "t2", "WRITE", "ALLOW"),
                new RuntimeScan.ClusterAcl("User:a", "TOPIC", "LITERAL", "t1", "READ", "ALLOW"),
                new RuntimeScan.ClusterAcl("User:a", "GROUP", "LITERAL", "g", "READ", "ALLOW"),
                new RuntimeScan.ClusterAcl("User:a", "TOPIC", "LITERAL", "t1", "DESCRIBE", "ALLOW"));
        List<RuntimeScan.ClusterAcl> reversed = new java.util.ArrayList<>(acls);
        java.util.Collections.reverse(reversed);
        String md = RuntimeScan.driftMarkdown(RuntimeScan.drift(List.of(), acls, GIT, GRANTS, List.of()), "c");
        assertEquals(md, RuntimeScan.driftMarkdown(RuntimeScan.drift(List.of(), reversed, GIT, GRANTS, List.of()), "c"));
        assertTrue(md.indexOf("`User:a`: READ on group") < md.indexOf("`User:a`: DESCRIBE on topic"), md);
    }

    @Test
    void unusedTopicsAreQuietOnesNotInProdRespectingTheirExpectedCadence() {
        Catalog prod = new Catalog(null, "prod", List.of(), List.of(new Catalog.Topic("orders.created.v1", "team-orders", 6, null)),
                List.of(), List.of(), List.of());
        List<RuntimeScan.Activity> activity = List.of(
                new RuntimeScan.Activity("orders.created.v1", Instant.parse("2026-01-01T00:00:00Z"), false), // in prod
                new RuntimeScan.Activity("orders.yearly-report.v1", Instant.parse("2026-06-01T00:00:00Z"), false), // within P1Y
                new RuntimeScan.Activity("orders.trial.v1", Instant.parse("2027-01-01T00:00:00Z"), false), // 59 days quiet
                new RuntimeScan.Activity("orders.never.v1", null, false), // never written
                new RuntimeScan.Activity("orders.read.v1", null, true)); // someone reads it now
        List<RuntimeScan.Unused> unused = RuntimeScan.unused(GIT, activity, prod, 30, NOW);
        assertEquals(List.of("orders.never.v1", "orders.trial.v1"), unused.stream().map(RuntimeScan.Unused::topic).toList());
        assertEquals(List.of("orders.never.v1", "orders.trial.v1", "orders.yearly-report.v1"),
                RuntimeScan.unused(GIT, activity, prod, 30, Instant.parse("2027-07-01T00:00:00Z")).stream()
                        .map(RuntimeScan.Unused::topic).toList());
        String md = RuntimeScan.unusedMarkdown(unused, "kaas-dev", NOW);
        assertTrue(md.contains("| `orders.never.v1` | team-orders | never | 30 days |"), md);
    }

    @Test
    void expectedEveryReadsPeriodsAndDurations() {
        assertEquals(365, RuntimeScan.expectedEvery("P1Y").toDays());
        assertEquals(2, RuntimeScan.expectedEvery("PT48H").toDays());
        assertEquals(null, RuntimeScan.expectedEvery("yearly"));
    }
}
