package io.github.gennady73.castle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.model.AsyncApiReader;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.model.Finding;
import io.github.gennady73.castle.model.YamlLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Early warning for spec drift: Castle's reader must read every official AsyncAPI example
 * (copied into test resources, see its README) without losing channels or operations. The only
 * finding allowed is Castle's own rule that a channel needs an address, because AsyncAPI lets a
 * channel leave it out (for example a dynamic reply channel).
 */
class AsyncApiSpecExamplesTest {

    static final Path DIR = Path.of("src/test/resources/asyncapi-spec-examples");

    static Stream<Path> examples() throws Exception {
        List<Path> files;
        try (Stream<Path> s = Files.list(DIR)) {
            files = s.filter(p -> p.toString().endsWith(".yml")).sorted().toList();
        }
        assertFalse(files.isEmpty(), "no examples in " + DIR);
        return files.stream();
    }

    @ParameterizedTest
    @MethodSource("examples")
    void readsTheOfficialExample(Path file) throws Exception {
        String text = Files.readString(file);
        Map<?, ?> root = (Map<?, ?>) YamlLoader.load(text).root();
        AsyncApiReader.Result r = AsyncApiReader.read(text);
        CastleModel m = r.model();

        assertTrue(m.asyncapiVersion().startsWith("3."), m.asyncapiVersion());
        assertEquals(size(root.get("channels")), m.channels().size(), "channels");
        assertEquals(size(root.get("operations")), m.operations().size(), "operations");
        for (CastleModel.Operation op : m.operations()) {
            assertTrue(m.channel(op.channelId()).isPresent(), "operation " + op.id() + " lost its channel");
        }
        for (Finding f : r.findings()) {
            assertTrue(f.message().endsWith("has no address (the topic name)"), file.getFileName() + ": " + f.message());
            Map<?, ?> ch = (Map<?, ?>) ((Map<?, ?>) root.get("channels")).get(f.pointer().substring("/channels/".length()));
            assertTrue(ch.get("address") == null, "address was there: " + f.pointer());
        }
    }

    private static int size(Object o) {
        return o instanceof Map<?, ?> m ? m.size() : 0;
    }
}
