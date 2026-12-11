package io.github.gennady73.castle.policy;

import io.github.gennady73.castle.model.YamlLoader;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The fixed control catalogue shipped with Castle, the same for every organization. */
public record ControlCatalogue(List<Control> controls) {

    private static final String RESOURCE = "/castle/controls.yaml";

    public static ControlCatalogue builtIn() {
        try (InputStream in = ControlCatalogue.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing " + RESOURCE);
            }
            return fromYaml(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static ControlCatalogue fromYaml(String text) {
        Object root = YamlLoader.load(text).root();
        List<Control> controls = new ArrayList<>();
        if (root instanceof Map<?, ?> m && m.get("controls") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> c) {
                    controls.add(new Control(
                            String.valueOf(c.get("id")),
                            String.valueOf(c.get("intent")),
                            c.get("level") instanceof Number n ? n.intValue() : 0,
                            String.valueOf(c.get("by")),
                            String.valueOf(c.get("when")),
                            c.get("description") == null ? "" : String.valueOf(c.get("description")),
                            Boolean.TRUE.equals(c.get("early"))));
                }
            }
        }
        return new ControlCatalogue(List.copyOf(controls));
    }

    public Optional<Control> control(String id) {
        return controls.stream().filter(c -> c.id().equals(id)).findFirst();
    }

    /** Controls that apply at the given level, in catalogue order. */
    public List<Control> upTo(int level) {
        return controls.stream().filter(c -> c.level() <= level).toList();
    }

    /** Controls that run at the given level: those up to it, and early ones above it. */
    public List<Control> runningAt(int level) {
        return controls.stream().filter(c -> c.level() <= level || c.early()).toList();
    }
}
