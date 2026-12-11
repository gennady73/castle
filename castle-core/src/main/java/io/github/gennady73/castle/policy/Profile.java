package io.github.gennady73.castle.policy;

import io.github.gennady73.castle.model.Canonical;
import io.github.gennady73.castle.model.YamlLoader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The per-organization plug-in: default level, rules that raise it, capacity limits, allowed
 * classifications, and which team or group stands behind each human role.
 *
 * @param registryUrl the schema registry's Confluent-compatible API root that
 *        {@code schema-compatible} asks from CI (profile {@code registry.url}); null when the
 *        organization does not check schemas before merge
 */
public record Profile(
        int defaultLevel,
        List<RaiseRule> raiseIf,
        Limits limits,
        List<String> classifications,
        List<String> securityReviewClassifications,
        List<String> environments,
        Map<String, String> roles,
        Naming naming,
        String registryUrl) {

    /** Raises the level to {@code level} when every condition in {@code when} matches. */
    public record RaiseRule(Map<String, String> when, int level) {
        public String describe() {
            StringBuilder sb = new StringBuilder();
            when.forEach((k, v) -> {
                if (!sb.isEmpty()) {
                    sb.append(", ");
                }
                sb.append(k).append('=').append(v);
            });
            return sb.toString();
        }
    }

    /**
     * Topic limits for new topics. Each one is optional: {@code null} means no limit.
     *
     * @param minReplicas the replication floor; {@code min.insync.replicas} must also stay below
     *        the replica count so one broker can be down without stopping writes
     * @param maxBytesPerSecond the write budget of one topic at peak: the sum over the model's
     *        {@code send} operations on it of messagesPerSecond x avgMessageBytes x peakFactor
     */
    public record Limits(Long maxPartitions, Long maxRetentionMs, Long maxReplicas, Long minReplicas,
            Long maxRetentionBytes, Long maxMessageBytes, Long maxBytesPerSecond) {

        public static final Limits NONE = new Limits(null, null, null, null, null, null, null);
    }

    /**
     * Naming rules as templates (see {@link NamingTemplate}). A name passes when it matches any
     * one template in its list. {@code teams} replaces the lists for one owner team, so a large
     * team can keep its own convention.
     */
    public record Naming(List<NamingTemplate> topic, List<NamingTemplate> group, Map<String, Naming> teams) {

        /** The rules Castle used before templates: a team prefix, and the principal's own groups. */
        public static final Naming DEFAULT = new Naming(
                List.of(NamingTemplate.of("{prefix}*")),
                List.of(NamingTemplate.of("{principal}"), NamingTemplate.of("{principal}.*")),
                Map.of());

        public List<NamingTemplate> topicFor(String team) {
            Naming t = team == null ? null : teams.get(team);
            return t != null && t.topic() != null ? t.topic() : topic;
        }

        public List<NamingTemplate> groupFor(String team) {
            Naming t = team == null ? null : teams.get(team);
            return t != null && t.group() != null ? t.group() : group;
        }

        static Naming parse(Object raw, Naming fallback) {
            if (!(raw instanceof Map<?, ?> m)) {
                return fallback;
            }
            Map<String, Naming> teams = new LinkedHashMap<>();
            if (m.get("teams") instanceof Map<?, ?> t) {
                t.forEach((k, v) -> teams.put(String.valueOf(k), parse(v, new Naming(null, null, Map.of()))));
            }
            return new Naming(templates(m.get("topic"), fallback.topic()), templates(m.get("group"), fallback.group()),
                    Map.copyOf(teams));
        }

        private static List<NamingTemplate> templates(Object o, List<NamingTemplate> fallback) {
            if (o instanceof String s) {
                return List.of(NamingTemplate.of(s));
            }
            if (o instanceof List<?> l) {
                return l.stream().map(v -> NamingTemplate.of(String.valueOf(v))).toList();
            }
            return fallback;
        }
    }

    /** Role value meaning "the team that owns the topic in question". */
    public static final String OWNER_TEAM = "owner-team";

    public static Profile defaults() {
        return new Profile(1, List.of(), Limits.NONE,
                List.of("public", "internal", "sensitive", "secret"),
                List.of("sensitive", "secret"),
                List.of("dev", "test", "prod"),
                Map.of("human:data-owner", OWNER_TEAM),
                Naming.DEFAULT,
                null);
    }

    /**
     * The hash recorded in every verdict as {@code profileHash}, so a reviewer can see which rules
     * a verdict was made under. Taken over the parsed profile, so comments and key order don't count.
     */
    public String contentHash() {
        return Canonical.hash(this);
    }

    /** Team id behind a role such as {@code human:security}, or {@link #OWNER_TEAM}. */
    public String teamForRole(String role) {
        String value = roles.get(role);
        if (value == null) {
            return null;
        }
        return value.startsWith("team:") ? value.substring("team:".length()) : value;
    }

    @SuppressWarnings("unchecked")
    public static Profile fromYaml(String text) {
        Object root = YamlLoader.load(text).root();
        if (!(root instanceof Map<?, ?> raw)) {
            throw new IllegalArgumentException("Profile must be a YAML object");
        }
        Map<String, Object> m = (Map<String, Object>) raw;
        if (m.get("profile") instanceof Map<?, ?> nested) {
            m = (Map<String, Object>) nested;
        }
        Profile d = defaults();
        int defaultLevel = m.get("default") instanceof Number n ? n.intValue() : d.defaultLevel();
        if (defaultLevel < 0 || defaultLevel > 5) {
            throw new IllegalArgumentException("profile.default must be between 0 and 5");
        }
        List<RaiseRule> rules = new ArrayList<>();
        Object raise = m.get("raise_if");
        if (raise instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> rule) {
                    Map<String, String> when = new LinkedHashMap<>();
                    if (rule.get("when") instanceof Map<?, ?> w) {
                        w.forEach((k, v) -> when.put(String.valueOf(k), String.valueOf(v)));
                    }
                    int level = rule.get("level") instanceof Number n ? n.intValue() : 0;
                    rules.add(new RaiseRule(when, level));
                }
            }
        } else if (raise instanceof Map<?, ?> shorthand) {
            // Shorthand from the design docs: { env=prod: 3, classification=sensitive: 4 }
            shorthand.forEach((k, v) -> {
                String key = String.valueOf(k);
                int eq = key.indexOf('=');
                if (eq > 0 && v instanceof Number n) {
                    String field = key.substring(0, eq).trim();
                    if (field.equals("env")) {
                        field = "environment";
                    }
                    rules.add(new RaiseRule(Map.of(field, key.substring(eq + 1).trim()), n.intValue()));
                }
            });
        }
        Limits limits = d.limits();
        if (m.get("limits") instanceof Map<?, ?> l) {
            limits = new Limits(longOrNull(l.get("maxPartitions")), longOrNull(l.get("maxRetentionMs")),
                    longOrNull(l.get("maxReplicas")), longOrNull(l.get("minReplicas")),
                    longOrNull(l.get("maxRetentionBytes")), longOrNull(l.get("maxMessageBytes")),
                    longOrNull(l.get("maxBytesPerSecond")));
        }
        Map<String, String> roles = new LinkedHashMap<>(d.roles());
        if (m.get("roles") instanceof Map<?, ?> r) {
            r.forEach((k, v) -> roles.put(String.valueOf(k), String.valueOf(v)));
        }
        return new Profile(defaultLevel, List.copyOf(rules), limits,
                stringList(m.get("classifications"), d.classifications()),
                stringList(m.get("securityReviewClassifications"), d.securityReviewClassifications()),
                stringList(m.get("environments"), d.environments()),
                Map.copyOf(roles),
                Naming.parse(m.get("naming"), d.naming()),
                m.get("registry") instanceof Map<?, ?> reg && reg.get("url") instanceof String u && !u.isBlank()
                        ? u : null);
    }

    private static Long longOrNull(Object o) {
        return o instanceof Number n ? n.longValue() : null;
    }

    private static List<String> stringList(Object o, List<String> fallback) {
        if (o instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return fallback;
    }
}
