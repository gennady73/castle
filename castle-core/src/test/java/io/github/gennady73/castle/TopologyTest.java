package io.github.gennady73.castle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.diagram.View;
import io.github.gennady73.castle.topology.Topology;
import io.github.gennady73.castle.topology.Topology.Change;
import io.github.gennady73.castle.topology.Topology.Direction;
import io.github.gennady73.castle.topology.Topology.Link;
import io.github.gennady73.castle.topology.TopologyRenderers;
import java.util.List;
import org.junit.jupiter.api.Test;

class TopologyTest {

    private final Castle castle = new Castle();

    private Topology both() {
        return castle.topology(List.of(Fixtures.warehouse(), Fixtures.orders()), null, Fixtures.catalog(), null, false);
    }

    private Link link(Topology t, String service, String topic, Direction d) {
        return t.links().stream().filter(l -> l.service().equals(service) && l.topic().equals(topic)
                && l.direction() == d).findFirst().orElseThrow(() -> new AssertionError(t.links()));
    }

    @Test
    void joinsServicesAcrossModelsInStableOrder() {
        Topology t = both();
        assertEquals(List.of("orders-service", "warehouse-service"),
                t.services().stream().map(Topology.Service::id).toList());
        assertEquals(List.of("orders.order-created.v1", "warehouse.stock-reserved.v1"),
                t.topics().stream().map(Topology.Topic::name).toList());
        assertEquals(List.of("team-orders", "team-warehouse"), t.teams().stream().map(Topology.Team::id).toList());
        assertEquals("Orders", t.teams().get(0).name());

        Link produce = link(t, "orders-service", "orders.order-created.v1", Direction.PRODUCES);
        assertEquals("orders-service", produce.principal());
        Link consume = link(t, "warehouse-service", "orders.order-created.v1", Direction.CONSUMES);
        assertEquals("warehouse-service", consume.principal());
        assertTrue(t.links().stream().allMatch(l -> l.change() == Change.SAME));
        assertNull(t.approvalOutcome());
    }

    @Test
    void sameInputGivesSameTextWhateverTheOrder() {
        Topology reversed = castle.topology(List.of(Fixtures.orders(), Fixtures.warehouse()), null,
                Fixtures.catalog(), null, false);
        for (String format : List.of("mermaid", "json")) {
            assertEquals(castle.renderTopology(both(), format, View.DECISIONS),
                    castle.renderTopology(reversed, format, View.DECISIONS), format);
        }
    }

    @Test
    void topicOwnersComeFromTheCatalogThenPrefixes() {
        Topology t = both();
        assertEquals("team-orders", t.topics().get(0).owner());
        assertEquals("team-warehouse", t.topics().get(1).owner(), "new topic owned by prefix");
        assertEquals("6", String.valueOf(t.topics().get(1).settings().get("partitions")));
    }

    @Test
    void baseModelsMarkTheAddedConsumer() {
        Topology t = castle.topology(List.of(Fixtures.warehouse()),
                List.of(Fixtures.read("warehouse-service.base.asyncapi.yaml")), Fixtures.catalog(), null, false);
        assertEquals(Change.ADDED, link(t, "warehouse-service", "orders.order-created.v1", Direction.CONSUMES).change());
        assertEquals(Change.SAME, t.services().get(0).change());
        String d = castle.renderTopology(t, "mermaid", View.SIMPLE);
        assertTrue(d.contains("linkStyle 0 stroke:#2b8a3e"), d);
    }

    @Test
    void catalogTopicsAreOptional() {
        Topology without = castle.topology(List.of(Fixtures.warehouse()), null, Fixtures.catalog(), null, false);
        Topology with = castle.topology(List.of(Fixtures.orders()), null, Fixtures.catalog(), null, true);
        assertEquals(2, without.topics().size());
        assertTrue(with.topics().stream().anyMatch(x -> x.name().equals("orders.order-created.v1") && !x.catalogOnly()));
    }

    @Test
    void mermaidGroupsByTeamAndShowsApprovals() {
        ApprovalResult approvals = new ApprovalResult(ApprovalResult.Outcome.WAITING, "sha256:x", List.of(
                new ApprovalResult.Item("owner-consent", "team-orders", "consumes orders.order-created.v1", null)),
                List.of());
        Topology t = castle.topology(List.of(Fixtures.warehouse(), Fixtures.orders()), null, Fixtures.catalog(),
                approvals, false);
        assertEquals("WAITING", t.approvalOutcome());
        String d = castle.renderTopology(t, "mermaid", View.DECISIONS);
        assertTrue(d.startsWith("flowchart LR\n  subgraph g0[\"Orders (team-orders)\"]"), d);
        assertTrue(d.contains("warehouse.stock-reserved.v1 | p=6"), d);
        assertTrue(d.contains("Approvals: WAITING<br/>#8987; team-orders"), d);
        assertTrue(d.contains("style g0 stroke:#e67700"), d);
        assertTrue(d.contains("classDef service fill:#eef3ff,stroke:#3b5bdb,color:#1a1a1a"), "dark themes need explicit text colour");
    }

    @Test
    void jsonCarriesTheFormatVersion() {
        String json = castle.renderTopology(both(), "json", View.SIMPLE);
        assertTrue(json.contains("\"formatVersion\" : 1"), json);
        assertTrue(json.contains("\"direction\" : \"CONSUMES\""), json);
    }

    @Test
    void unknownFormatNamesTheKnownOnes() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> castle.renderTopology(both(), "visio", View.SIMPLE));
        assertTrue(e.getMessage().contains("mermaid, json"), e.getMessage());
        assertEquals(List.of("mermaid", "json"), TopologyRenderers.formats());
    }
}
