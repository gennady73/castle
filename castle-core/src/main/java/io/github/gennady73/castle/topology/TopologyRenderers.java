package io.github.gennady73.castle.topology;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;

/** The built-in renderers plus any found on the class path through {@link ServiceLoader}. */
public final class TopologyRenderers {

    private static final List<TopologyRenderer> BUILT_IN = List.of(new MermaidTopologyRenderer(), new JsonTopologyRenderer());

    private TopologyRenderers() {
    }

    /** Every renderer by format. A built-in format cannot be replaced by a plug-in. */
    public static Map<String, TopologyRenderer> all() {
        Map<String, TopologyRenderer> all = new LinkedHashMap<>();
        BUILT_IN.forEach(r -> all.put(r.format(), r));
        ServiceLoader.load(TopologyRenderer.class).forEach(r -> all.putIfAbsent(r.format(), r));
        return all;
    }

    public static Optional<TopologyRenderer> byFormat(String format) {
        return Optional.ofNullable(all().get(format));
    }

    public static List<String> formats() {
        return List.copyOf(all().keySet());
    }
}
