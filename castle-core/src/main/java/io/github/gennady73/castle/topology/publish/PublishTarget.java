package io.github.gennady73.castle.topology.publish;

import io.github.gennady73.castle.diagram.View;
import io.github.gennady73.castle.model.YamlLoader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * One entry of {@code diagram.publish} in the profile: which publisher, for which scope, in which
 * format and view, with the publisher's own settings.
 *
 * <pre>
 * diagram:
 *   publish:
 *     - { to: mr-note, scope: change, format: mermaid, view: decisions }
 *     - { to: confluence, scope: catalog, space: KAAS, page: "Kafka topology" }
 * </pre>
 */
public record PublishTarget(String to, String scope, String format, View view, Map<String, String> settings) {

    /** One merge request: the changed models against their base. */
    public static final String CHANGE = "change";
    /** Every model in the catalog. */
    public static final String CATALOG = "catalog";

    private static final Set<String> COMMON = Set.of("to", "scope", "format", "view");

    public PublishTarget {
        settings = settings == null ? Map.of() : Map.copyOf(settings);
    }

    /** The publish targets of a profile, in order. A profile without {@code diagram.publish} has none. */
    @SuppressWarnings("unchecked")
    public static List<PublishTarget> fromProfileYaml(String text) {
        Object root = YamlLoader.load(text).root();
        if (!(root instanceof Map<?, ?> m)) {
            return List.of();
        }
        if (m.get("profile") instanceof Map<?, ?> nested) {
            m = nested;
        }
        if (!(m.get("diagram") instanceof Map<?, ?> diagram) || diagram.get("publish") == null) {
            return List.of();
        }
        if (!(diagram.get("publish") instanceof List<?> list)) {
            throw new IllegalArgumentException("diagram.publish must be a list");
        }
        List<PublishTarget> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            if (!(list.get(i) instanceof Map<?, ?> e)) {
                throw new IllegalArgumentException("diagram.publish[" + i + "] must be an object");
            }
            String to = str(e.get("to"));
            if (to == null) {
                throw new IllegalArgumentException("diagram.publish[" + i + "] needs 'to', the publisher's name");
            }
            String scope = str(e.get("scope"));
            if (!CHANGE.equals(scope) && !CATALOG.equals(scope)) {
                throw new IllegalArgumentException("diagram.publish[" + i + "].scope must be change or catalog");
            }
            String format = str(e.get("format"));
            String view = str(e.get("view"));
            Map<String, String> settings = new LinkedHashMap<>();
            ((Map<Object, Object>) e).forEach((k, v) -> {
                if (!COMMON.contains(String.valueOf(k)) && v != null) {
                    settings.put(String.valueOf(k), String.valueOf(v));
                }
            });
            out.add(new PublishTarget(to, scope, format == null ? "mermaid" : format,
                    view == null ? View.SIMPLE : View.valueOf(view.toUpperCase(Locale.ROOT)), settings));
        }
        return List.copyOf(out);
    }

    private static String str(Object o) {
        return o == null || String.valueOf(o).isBlank() ? null : String.valueOf(o);
    }
}
