package io.github.gennady73.castle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.complete.CompletionItem;
import io.github.gennady73.castle.diagram.View;
import java.util.List;
import org.junit.jupiter.api.Test;

class CompletionAndDiagramTest {

    private final Castle castle = new Castle();

    private List<String> labels(String text, int line, int column) {
        return castle.complete(text, line, column, Fixtures.profile(), Fixtures.catalog()).stream()
                .map(CompletionItem::label).toList();
    }

    @Test
    void ownerOffersCatalogTeamsEvenInBrokenYaml() {
        String text = "asyncapi: 3.0.0\ninfo:\n  x-castle-owner: team-w\n  title: [unclosed\n";
        assertEquals(List.of("team-warehouse"), labels(text, 3, 25));
        assertEquals(3, labels("info:\n  x-castle-owner: \n", 2, 19).size());
    }

    @Test
    void classificationOffersProfileValues() {
        assertEquals(List.of("public", "internal", "sensitive", "secret"),
                labels("channels:\n  a:\n    x-castle-classification: \n", 3, 30));
    }

    @Test
    void channelRefOffersChannelsOfThisModel() {
        String text = Fixtures.warehouse();
        int line = text.lines().toList().indexOf("      $ref: '#/channels/orderCreated'") + 1;
        List<String> offers = labels(text, line, 13);
        assertEquals(List.of("#/channels/orderCreated", "#/channels/stockReserved"), offers);
    }

    @Test
    void addressOffersOwnerPrefixAndExistingTopics() {
        String text = "info:\n  x-castle-owner: team-warehouse\nchannels:\n  a:\n    address: \n";
        List<String> offers = labels(text, 5, 14);
        assertTrue(offers.contains("warehouse."));
        assertTrue(offers.contains("orders.order-created.v1"));
    }

    @Test
    void noOffersOnTheKeyItself() {
        assertTrue(labels("info:\n  x-castle-owner: x\n", 2, 4).isEmpty());
    }

    @Test
    void diagramMarksTheAddedConsumer() {
        String d = castle.diagram(Fixtures.warehouse(), Fixtures.read("warehouse-service.base.asyncapi.yaml"),
                View.DECISIONS, Fixtures.catalog());
        assertTrue(d.startsWith("flowchart LR"));
        assertTrue(d.contains("orders.order-created.v1"));
        assertTrue(d.contains("class t0 added"), d);
        assertTrue(d.contains("classDef app fill:#eef3ff,stroke:#3b5bdb,color:#1a1a1a"), "dark themes need explicit text colour");
        assertTrue(d.contains("warehouse.stock-reserved.v1 | p=6"), d);
        assertTrue(d.contains("owner: team-orders"));
    }

    @Test
    void simpleViewHidesOverrides() {
        String d = castle.diagram(Fixtures.warehouse(), null, View.SIMPLE, Fixtures.catalog());
        assertTrue(!d.contains("p=6"), d);
        assertTrue(!d.contains("class t0 added"));
    }
}
