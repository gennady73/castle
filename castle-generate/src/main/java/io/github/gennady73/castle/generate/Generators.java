package io.github.gennady73.castle.generate;

import io.github.gennady73.castle.model.YamlLoader;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The generator targets Castle knows, and the profile section that configures them. */
public final class Generators {

    private static final List<Generator> ALL = List.of(new StrimziGenerator(), new RegistryGenerator());

    private Generators() {
    }

    public static List<String> targets() {
        return ALL.stream().map(Generator::target).toList();
    }

    public static Optional<Generator> byTarget(String target) {
        return ALL.stream().filter(g -> g.target().equals(target)).findFirst();
    }

    /** The {@code generators.<target>} section of a profile file, or an empty map. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> settings(String profileText, String target) {
        if (profileText == null) {
            return Map.of();
        }
        Object root = YamlLoader.load(profileText).root();
        if (!(root instanceof Map<?, ?> m)) {
            return Map.of();
        }
        if (m.get("profile") instanceof Map<?, ?> nested) {
            m = nested;
        }
        if (m.get("generators") instanceof Map<?, ?> gens && gens.get(target) instanceof Map<?, ?> s) {
            return (Map<String, Object>) s;
        }
        return Map.of();
    }
}
