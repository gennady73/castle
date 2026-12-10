package io.github.gennady73.castle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.model.AsyncApiReader;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.model.ModelDocument;
import io.github.gennady73.castle.model.ModelParseException;
import io.github.gennady73.castle.model.SourceRange;
import io.github.gennady73.castle.model.YamlLoader;
import org.junit.jupiter.api.Test;

class ModelTest {

    @Test
    void keepsSourceRangesByPointer() {
        ModelDocument doc = YamlLoader.load("""
                a:
                  b: 1
                  c:
                    - x
                    - y
                """);
        assertEquals(new SourceRange(2, 6, 2, 7), doc.ranges().get("/a/b"));
        assertEquals(5, doc.rangeOf("/a/c/1").startLine());
        assertEquals(2, doc.rangeOf("/a/b/missing").startLine(), "falls back to the closest ancestor");
        assertEquals(1L, doc.at("/a/b"));
    }

    @Test
    void readsTheExampleModel() {
        AsyncApiReader.Result r = AsyncApiReader.read(Fixtures.warehouse());
        assertTrue(r.valid(), r.findings().toString());
        CastleModel m = r.model();
        assertEquals("team-warehouse", m.info().owner());
        assertEquals("prod", m.info().environment());
        assertEquals(2, m.channels().size());
        assertEquals("orderCreated", m.operations().get(0).channelId());
        assertEquals(6L, m.channel("stockReserved").orElseThrow().topicSettings().get("partitions"));
        assertEquals("./schemas/order-created-v1.avsc",
                m.channel("orderCreated").orElseThrow().messages().get(0).schemaRef());
    }

    @Test
    void topicSettingsComeFromKafkaBindingsThenOverrides() {
        AsyncApiReader.Result r = AsyncApiReader.read("""
                asyncapi: 3.0.0
                info: { title: x, version: '1' }
                channels:
                  t:
                    address: a.t.v1
                    bindings:
                      kafka:
                        partitions: 3
                        replicas: 2
                        topicConfiguration:
                          cleanup.policy: [delete, compact]
                          retention.ms: 1000
                    x-castle-overrides:
                      retention.ms: 2000
                """);
        assertTrue(r.valid(), r.findings().toString());
        CastleModel.Channel ch = r.model().channel("t").orElseThrow();
        assertEquals(3L, ch.topicSettings().get("partitions"));
        assertEquals(2L, ch.topicSettings().get("replicas"));
        assertEquals("delete,compact", ch.topicSettings().get("cleanup.policy"));
        assertEquals(2000L, ch.topicSettings().get("retention.ms"), "x-castle-overrides wins");
        assertEquals("/channels/t/bindings/kafka/partitions", ch.settingPointers().get("partitions"));
        assertEquals("/channels/t/x-castle-overrides/retention.ms", ch.settingPointers().get("retention.ms"));
    }

    @Test
    void reportsStructuralProblemsWithLines() {
        AsyncApiReader.Result r = AsyncApiReader.read("""
                asyncapi: 2.6.0
                info: { title: x, version: '1' }
                operations:
                  op:
                    action: publish
                    channel:
                      $ref: '#/channels/nope'
                """);
        assertFalse(r.valid());
        assertEquals(3, r.findings().size(), r.findings().toString());
        assertEquals(1, r.findings().get(0).range().startLine());
        assertTrue(r.findings().stream().anyMatch(f -> f.message().contains("unknown channel")
                && f.range().startLine() == 7));
    }

    @Test
    void hashIgnoresFormattingCommentsAndKeyOrder() {
        String a = "asyncapi: 3.0.0\ninfo: {title: t, version: '1'}\n";
        String b = "# comment\ninfo:\n  version: '1'\n  title: t\nasyncapi: 3.0.0\n";
        String c = "asyncapi: 3.0.0\ninfo: {title: t, version: '2'}\n";
        assertEquals(new Castle().hash(a), new Castle().hash(b));
        assertNotEquals(new Castle().hash(a), new Castle().hash(c));
        assertTrue(new Castle().hash(a).startsWith("sha256:"));
    }

    @Test
    void invalidYamlCarriesItsPosition() {
        ModelParseException e = assertThrows(ModelParseException.class, () -> YamlLoader.load("a: [1, 2\nb: 3\n"));
        assertTrue(e.range().startLine() >= 1);
    }
}
