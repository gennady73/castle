package io.github.gennady73.castle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.diagram.View;
import io.github.gennady73.castle.topology.publish.PublishTarget;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PublishTargetTest {

    @Test
    void readsTargetsWithTheirOwnSettings() {
        List<PublishTarget> targets = PublishTarget.fromProfileYaml("""
                profile:
                  default: 1
                  diagram:
                    publish:
                      - { to: mr-note, scope: change, view: decisions }
                      - { to: confluence, scope: catalog, format: mermaid, space: KAAS, page: "Kafka topology" }
                """);
        assertEquals(2, targets.size());
        PublishTarget note = targets.get(0);
        assertEquals("mermaid", note.format(), "mermaid is the default format");
        assertEquals(View.DECISIONS, note.view());
        assertEquals(Map.of(), note.settings());
        PublishTarget page = targets.get(1);
        assertEquals(PublishTarget.CATALOG, page.scope());
        assertEquals(View.SIMPLE, page.view());
        assertEquals(Map.of("space", "KAAS", "page", "Kafka topology"), page.settings());
    }

    @Test
    void aProfileWithoutDiagramPublishesNothing() {
        assertTrue(PublishTarget.fromProfileYaml(Fixtures.read("profile.yaml")).isEmpty());
    }

    @Test
    void badEntriesSayWhatIsWrong() {
        IllegalArgumentException noTo = assertThrows(IllegalArgumentException.class,
                () -> PublishTarget.fromProfileYaml("diagram:\n  publish:\n    - { scope: change }\n"));
        assertTrue(noTo.getMessage().contains("diagram.publish[0] needs 'to'"), noTo.getMessage());
        IllegalArgumentException scope = assertThrows(IllegalArgumentException.class,
                () -> PublishTarget.fromProfileYaml("diagram:\n  publish:\n    - { to: file, scope: everything }\n"));
        assertTrue(scope.getMessage().contains("scope must be change or catalog"), scope.getMessage());
    }
}
