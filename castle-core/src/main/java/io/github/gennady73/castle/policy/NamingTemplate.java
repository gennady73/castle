package io.github.gennady73.castle.policy;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * A naming rule written as a template, such as {@code {prefix}{name}.v{version}} or
 * {@code {principal}.*}. Literal text must appear as written. Placeholders:
 * <ul>
 * <li>{@code {principal}}: the operation's principal (consumer groups only);</li>
 * <li>{@code {team}}: the owner team id from {@code x-castle-owner};</li>
 * <li>{@code {prefix}}: any of the owner team's prefixes in the catalog;</li>
 * <li>{@code {environment}}: {@code x-castle-environment};</li>
 * <li>{@code {name}}: one lowercase word or kebab-case words, such as {@code stock-reserved};</li>
 * <li>{@code {version}}: a number;</li>
 * <li>{@code *}: any text, at least one character.</li>
 * </ul>
 */
public final class NamingTemplate {

    /** Placeholders filled from the model or the catalog. */
    public static final Set<String> VALUES = Set.of("principal", "team", "prefix", "environment");
    /** Placeholders that stand for a shape rather than a value. */
    public static final Map<String, String> SHAPES = Map.of(
            "name", "[a-z0-9]+(?:-[a-z0-9]+)*",
            "version", "[0-9]+");

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z]+)}|\\*");

    private final String template;

    private NamingTemplate(String template) {
        this.template = template;
    }

    /** Parses a template, rejecting unknown placeholders so a typo in the profile fails early. */
    public static NamingTemplate of(String template) {
        if (template == null || template.isBlank()) {
            throw new IllegalArgumentException("A naming template must not be empty");
        }
        Matcher m = PLACEHOLDER.matcher(template);
        while (m.find()) {
            String p = m.group(1);
            if (p != null && !VALUES.contains(p) && !SHAPES.containsKey(p)) {
                throw new IllegalArgumentException("Unknown placeholder {" + p + "} in naming template '" + template
                        + "'. Known: " + VALUES.stream().sorted().map(v -> "{" + v + "}").toList() + ", "
                        + SHAPES.keySet().stream().sorted().map(v -> "{" + v + "}").toList() + " and *");
            }
        }
        return new NamingTemplate(template);
    }

    @JsonValue
    public String template() {
        return template;
    }

    /** The value placeholders this template uses. */
    public Set<String> uses() {
        Matcher m = PLACEHOLDER.matcher(template);
        return m.results().map(r -> r.group(1)).filter(p -> p != null && VALUES.contains(p))
                .collect(Collectors.toSet());
    }

    /**
     * Whether {@code name} matches, with each value placeholder standing for any one of its
     * values. A placeholder without values never matches.
     */
    public boolean matches(String name, Map<String, List<String>> values) {
        StringBuilder regex = new StringBuilder();
        Matcher m = PLACEHOLDER.matcher(template);
        int last = 0;
        while (m.find()) {
            regex.append(Pattern.quote(template.substring(last, m.start())));
            String p = m.group(1);
            if (p == null) {
                regex.append(".+");
            } else if (SHAPES.containsKey(p)) {
                regex.append("(?:").append(SHAPES.get(p)).append(')');
            } else {
                List<String> vs = values.getOrDefault(p, List.of()).stream().filter(v -> v != null && !v.isEmpty())
                        .toList();
                if (vs.isEmpty()) {
                    return false;
                }
                regex.append("(?:").append(vs.stream().map(Pattern::quote).collect(Collectors.joining("|")))
                        .append(')');
            }
            last = m.end();
        }
        regex.append(Pattern.quote(template.substring(last)));
        return Pattern.matches(regex.toString(), name);
    }

    @Override
    public String toString() {
        return template;
    }
}
