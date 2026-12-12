package io.github.gennady73.castle.topology;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Writes the topology itself as JSON, for tools that draw their own picture. The structure is
 * versioned by {@link Topology#formatVersion()}.
 */
public final class JsonTopologyRenderer implements TopologyRenderer {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    @Override
    public String format() {
        return "json";
    }

    @Override
    public String fileExtension() {
        return "json";
    }

    @Override
    public String render(Topology topology, Options options) {
        try {
            return MAPPER.writeValueAsString(topology) + "\n";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
