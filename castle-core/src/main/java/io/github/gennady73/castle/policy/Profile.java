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
 * @param defaultRates rates assumed below level 3 for operations that declare none; null when
 *        the profile sets no {@code defaults.rates}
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
        String registryUrl,
        Rates defaultRates,
        Recertify recertify,
        Trial trial) {

    /**
     * Trial-run settings ({@code trial}). Thresholds the model does not set come from here.
     *
     * @param required whether approvals need passing trial evidence from level 3 ({@code trial-run}).
     *        Off by default while phase 3 rolls out, so existing level 3 pipelines keep working
     * @param durationSeconds how long the load runs
     * @param warmupSeconds the first seconds of the load, left out of the latency percentiles so
     *        connection set-up and leader elections don't count as the design's latency
     * @param minThroughputRatio share of the target rate a producer must reach, 0 to 1
     * @param maxProduceP99Ms p99 of the time from send to broker acknowledgement
     * @param maxEndToEndP99Ms p99 of the time from send to receipt by a consumer
     * @param maxErrorRate failed sends as a share of all sends, 0 to 1
     * @param maxConsumerLag lag limit for consumers whose operation sets no {@code maxConsumerLag}
     * @param feedMessagesPerSecond rate of the synthetic producer for topics the model only reads
     */
    public record Trial(boolean required, int durationSeconds, int warmupSeconds, double minThroughputRatio, long maxProduceP99Ms,
            long maxEndToEndP99Ms, double maxErrorRate, long maxConsumerLag, double feedMessagesPerSecond) {

        public static final Trial DEFAULT = new Trial(false, 60, 10, 0.95, 200, 1000, 0.0, 10_000, 10);
    }

    /**
     * How often data owners confirm access ({@code access-recertified}): {@code recertify.days},
     * default 90, and shorter periods per classification. Each value is 1 to {@value #MAX_RECERTIFY_DAYS}
     * days, so a profile can't empty the control by setting years.
     */
    public record Recertify(int days, Map<String, Integer> byClassification) {

        public static final Recertify DEFAULT = new Recertify(90, Map.of());

        public Recertify {
            byClassification = byClassification == null ? Map.of() : Map.copyOf(byClassification);
        }

        public int daysFor(String classification) {
            Integer own = classification == null ? null : byClassification.get(classification);
            return own != null ? Math.min(own, days) : days;
        }
    }

    public static final int MAX_RECERTIFY_DAYS = 365;

    /**
     * Rates assumed for an operation that declares none, below level 3 only ({@code defaults.rates}).
     * From level 3 rates must be declared, so the default never reaches prod.
     */
    public record Rates(double messagesPerSecond, double avgMessageBytes, double peakFactor) {

        public double peakBytesPerSecond() {
            return messagesPerSecond * avgMessageBytes * peakFactor;
        }
    }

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
            Long maxRetentionBytes, Long maxMessageBytes, Long maxBytesPerSecond,
            Map<String, Limits> byClassification, Long teamMaxBytesPerSecond, Map<String, Long> teamBudgets) {

        public static final Limits NONE = new Limits(null, null, null, null, null, null, null, Map.of(), null, Map.of());

        public Limits {
            byClassification = byClassification == null ? Map.of() : Map.copyOf(byClassification);
            teamBudgets = teamBudgets == null ? Map.of() : Map.copyOf(teamBudgets);
        }

        /** The peak write budget of one team over all its topics: its own entry, else the general one. */
        public Long teamBudget(String team) {
            Long own = team == null ? null : teamBudgets.get(team);
            return own != null ? own : teamMaxBytesPerSecond;
        }

        /**
         * The limits for a topic of this classification: for each limit, the tighter of the general
         * value and the classification's own ({@code limits.byClassification}). A minimum, such as
         * {@code minReplicas}, takes the higher value.
         */
        public Limits forClassification(String classification) {
            Limits c = classification == null ? null : byClassification.get(classification);
            if (c == null) {
                return this;
            }
            return new Limits(min(maxPartitions, c.maxPartitions), min(maxRetentionMs, c.maxRetentionMs),
                    min(maxReplicas, c.maxReplicas), max(minReplicas, c.minReplicas),
                    min(maxRetentionBytes, c.maxRetentionBytes), min(maxMessageBytes, c.maxMessageBytes),
                    min(maxBytesPerSecond, c.maxBytesPerSecond), Map.of(), teamMaxBytesPerSecond, teamBudgets);
        }

        private static Long min(Long a, Long b) {
            return a == null ? b : b == null ? a : Long.valueOf(Math.min(a, b));
        }

        private static Long max(Long a, Long b) {
            return a == null ? b : b == null ? a : Long.valueOf(Math.max(a, b));
        }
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
                null,
                null,
                Recertify.DEFAULT,
                Trial.DEFAULT);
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
            Map<String, Limits> byClassification = new LinkedHashMap<>();
            if (l.get("byClassification") instanceof Map<?, ?> bc) {
                for (Map.Entry<?, ?> e : bc.entrySet()) {
                    if (!(e.getValue() instanceof Map<?, ?> cl)) {
                        throw new IllegalArgumentException("limits.byClassification." + e.getKey() + " must be an object");
                    }
                    byClassification.put(String.valueOf(e.getKey()), limits(cl, Map.of()));
                }
            }
            limits = limits(l, byClassification);
        }
        Map<String, String> roles = new LinkedHashMap<>(d.roles());
        if (m.get("roles") instanceof Map<?, ?> r) {
            r.forEach((k, v) -> roles.put(String.valueOf(k), String.valueOf(v)));
        }
        List<String> classifications = stringList(m.get("classifications"), d.classifications());
        for (String c : limits.byClassification().keySet()) {
            if (!classifications.contains(c)) {
                throw new IllegalArgumentException("limits.byClassification names '" + c + "', which is not one of "
                        + classifications);
            }
        }
        return new Profile(defaultLevel, List.copyOf(rules), limits,
                classifications,
                stringList(m.get("securityReviewClassifications"), d.securityReviewClassifications()),
                stringList(m.get("environments"), d.environments()),
                Map.copyOf(roles),
                Naming.parse(m.get("naming"), d.naming()),
                m.get("registry") instanceof Map<?, ?> reg && reg.get("url") instanceof String u && !u.isBlank()
                        ? u : null,
                m.get("defaults") instanceof Map<?, ?> defs ? rates(defs.get("rates")) : null,
                recertify(m.get("recertify"), classifications),
                trial(m.get("trial")));
    }

    private static Trial trial(Object o) {
        Trial d = Trial.DEFAULT;
        if (o == null) {
            return d;
        }
        if (!(o instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("trial must be an object");
        }
        Trial t = new Trial(
                m.get("required") instanceof Boolean b ? b : d.required(),
                (int) number(m, "durationSeconds", d.durationSeconds(), 1, 3600),
                (int) number(m, "warmupSeconds", d.warmupSeconds(), 0, 600),
                number(m, "minThroughputRatio", d.minThroughputRatio(), 0, 1),
                (long) number(m, "maxProduceP99Ms", d.maxProduceP99Ms(), 1, 600_000),
                (long) number(m, "maxEndToEndP99Ms", d.maxEndToEndP99Ms(), 1, 600_000),
                number(m, "maxErrorRate", d.maxErrorRate(), 0, 1),
                (long) number(m, "maxConsumerLag", d.maxConsumerLag(), 0, Long.MAX_VALUE),
                number(m, "feedMessagesPerSecond", d.feedMessagesPerSecond(), 0.1, 1_000_000));
        if (t.warmupSeconds() >= t.durationSeconds()) {
            throw new IllegalArgumentException("trial.warmupSeconds must be shorter than trial.durationSeconds");
        }
        return t;
    }

    private static double number(Map<?, ?> m, String key, double fallback, double min, double max) {
        Object v = m.get(key);
        if (v == null) {
            return fallback;
        }
        if (!(v instanceof Number n) || n.doubleValue() < min || n.doubleValue() > max) {
            throw new IllegalArgumentException("trial." + key + " must be a number from " + fmt(min) + " to " + fmt(max)
                    + ", got " + v);
        }
        return n.doubleValue();
    }

    private static String fmt(double d) {
        return d == Math.rint(d) && Math.abs(d) < 1e15 ? String.valueOf((long) d) : String.valueOf(d);
    }

    private static Limits limits(Map<?, ?> l, Map<String, Limits> byClassification) {
        return new Limits(longOrNull(l.get("maxPartitions")), longOrNull(l.get("maxRetentionMs")),
                longOrNull(l.get("maxReplicas")), longOrNull(l.get("minReplicas")),
                longOrNull(l.get("maxRetentionBytes")), longOrNull(l.get("maxMessageBytes")),
                longOrNull(l.get("maxBytesPerSecond")), byClassification, longOrNull(l.get("teamMaxBytesPerSecond")),
                teamBudgets(l.get("teamBudgets")));
    }

    private static Map<String, Long> teamBudgets(Object o) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (o instanceof Map<?, ?> m) {
            m.forEach((k, v) -> {
                if (!(v instanceof Number n)) {
                    throw new IllegalArgumentException("limits.teamBudgets." + k + " must be bytes per second");
                }
                out.put(String.valueOf(k), n.longValue());
            });
        }
        return out;
    }

    private static Rates rates(Object o) {
        if (!(o instanceof Map<?, ?> m)) {
            return null;
        }
        if (!(m.get("messagesPerSecond") instanceof Number mps) || !(m.get("avgMessageBytes") instanceof Number bytes)) {
            throw new IllegalArgumentException("defaults.rates needs messagesPerSecond and avgMessageBytes");
        }
        double peak = m.get("peakFactor") instanceof Number pf ? pf.doubleValue() : 1;
        return new Rates(mps.doubleValue(), bytes.doubleValue(), peak);
    }

    private static Recertify recertify(Object o, List<String> classifications) {
        if (!(o instanceof Map<?, ?> m)) {
            return Recertify.DEFAULT;
        }
        int days = m.get("days") == null ? Recertify.DEFAULT.days() : recertifyDays(m.get("days"), "recertify.days");
        Map<String, Integer> byClassification = new LinkedHashMap<>();
        if (m.get("byClassification") instanceof Map<?, ?> bc) {
            bc.forEach((k, v) -> {
                String c = String.valueOf(k);
                if (!classifications.contains(c)) {
                    throw new IllegalArgumentException("recertify.byClassification names '" + c + "', which is not one of "
                            + classifications);
                }
                byClassification.put(c, recertifyDays(v, "recertify.byClassification." + c));
            });
        }
        return new Recertify(days, byClassification);
    }

    private static int recertifyDays(Object v, String key) {
        if (!(v instanceof Number n) || n.intValue() < 1 || n.intValue() > MAX_RECERTIFY_DAYS) {
            throw new IllegalArgumentException(key + " must be a number of days from 1 to " + MAX_RECERTIFY_DAYS
                    + ", got " + v);
        }
        return n.intValue();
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
