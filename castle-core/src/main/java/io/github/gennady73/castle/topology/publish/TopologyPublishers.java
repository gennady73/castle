package io.github.gennady73.castle.topology.publish;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;

/** Publishers found on the class path through {@link ServiceLoader}, by name. The first one found for a name wins. */
public final class TopologyPublishers {

    private TopologyPublishers() {
    }

    public static Map<String, TopologyPublisher> all() {
        Map<String, TopologyPublisher> all = new LinkedHashMap<>();
        ServiceLoader.load(TopologyPublisher.class).forEach(p -> all.putIfAbsent(p.name(), p));
        return all;
    }

    public static Optional<TopologyPublisher> byName(String name) {
        return Optional.ofNullable(all().get(name));
    }

    public static List<String> names() {
        return all().keySet().stream().sorted().toList();
    }
}
