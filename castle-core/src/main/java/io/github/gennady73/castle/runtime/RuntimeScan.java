package io.github.gennady73.castle.runtime;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.recertify.Grant;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The scheduled runtime controls, as pure functions of what Git says and what the cluster shows.
 * Both only report; nothing here changes the cluster.
 *
 * <ul>
 * <li>{@code no-drift} (level 5): topics and ACLs on the cluster that no resource in Git declares.
 * Argo CD already reports resources that differ from Git; this covers what it can't see.</li>
 * <li>{@code unused-resources} (below level 3): topics in Git with no write for a while and no
 * active consumer, which the prod catalog doesn't have either: cleanup candidates.</li>
 * </ul>
 */
public final class RuntimeScan {

    /** Annotation a model's channel can set through the generator: how rarely the topic is used by design. */
    public static final String EXPECTED_EVERY_ANNOTATION = "castle.io/expected-every";

    private RuntimeScan() {
    }

    /** A topic as Git declares it: its name, owner and annotations. */
    public record GitTopic(String name, String owner, Map<String, String> annotations) {
    }

    /** One ACL binding on the cluster, flattened. */
    public record ClusterAcl(String principal, String resourceType, String patternType, String resource,
            String operation, String permission) {
    }

    /** What the cluster says about one topic's use. */
    public record Activity(String topic, Instant lastWrite, boolean activeConsumer) {
    }

    public record DriftReport(List<String> unmanagedTopics, List<ClusterAcl> unmanagedAcls) {
        public boolean clean() {
            return unmanagedTopics.isEmpty() && unmanagedAcls.isEmpty();
        }
    }

    public record Unused(String topic, String owner, Instant lastWrite, Duration window) {
    }

    /**
     * Cluster topics and ALLOW ACLs that no {@code KafkaTopic} or {@code KafkaUser} in Git declares.
     * Topics whose names start with one of {@code ignorePrefixes} (internal and operator topics)
     * are skipped. A principal matches its KafkaUser by name, with {@code User:} and {@code CN=}
     * stripped, so TLS and SCRAM users both match.
     */
    public static DriftReport drift(List<String> clusterTopics, List<ClusterAcl> clusterAcls, List<GitTopic> gitTopics,
            List<Grant> gitGrants, List<String> ignorePrefixes) {
        Set<String> declared = new HashSet<>();
        gitTopics.forEach(t -> declared.add(t.name()));
        List<String> topics = clusterTopics.stream()
                .filter(t -> ignorePrefixes.stream().noneMatch(t::startsWith))
                .filter(t -> !declared.contains(t))
                .sorted().toList();
        Set<String> granted = new HashSet<>();
        for (Grant g : gitGrants) {
            for (String op : g.operations()) {
                granted.add(key(g.principal(), g.resourceType(), g.patternType(), g.resource(), op));
            }
        }
        List<ClusterAcl> acls = new ArrayList<>();
        for (ClusterAcl a : clusterAcls) {
            if (!"ALLOW".equalsIgnoreCase(a.permission())) {
                continue; // a DENY never grants access
            }
            if (!granted.contains(key(principalName(a.principal()), a.resourceType(), a.patternType(), a.resource(),
                    a.operation()))) {
                acls.add(a);
            }
        }
        // The Admin API returns bindings in no fixed order; sort so the report (and its issue) is stable.
        acls.sort(java.util.Comparator.comparing(ClusterAcl::principal).thenComparing(ClusterAcl::resourceType)
                .thenComparing(ClusterAcl::resource).thenComparing(ClusterAcl::patternType)
                .thenComparing(ClusterAcl::operation));
        return new DriftReport(topics, List.copyOf(acls));
    }

    /**
     * Topics in Git (this environment) with no write within their window and no active consumer,
     * and not in the prod catalog. The window is {@code days}, or the topic's
     * {@code castle.io/expected-every} (ISO-8601 period, such as P1Y) when that is longer. A topic
     * that was never written counts as unused.
     */
    public static List<Unused> unused(List<GitTopic> gitTopics, List<Activity> activity, Catalog prodCatalog,
            int days, Instant now) {
        Map<String, Activity> byTopic = new java.util.HashMap<>();
        activity.forEach(a -> byTopic.put(a.topic(), a));
        List<Unused> out = new ArrayList<>();
        for (GitTopic t : gitTopics) {
            if (prodCatalog != null && prodCatalog.topic(t.name()).isPresent()) {
                continue;
            }
            Activity a = byTopic.get(t.name());
            if (a == null || a.activeConsumer()) {
                continue; // not on this cluster yet, or someone reads it now
            }
            Duration window = Duration.ofDays(days);
            Duration expected = expectedEvery(t.annotations().get(EXPECTED_EVERY_ANNOTATION));
            if (expected != null && expected.compareTo(window) > 0) {
                window = expected;
            }
            if (a.lastWrite() == null || a.lastWrite().plus(window).isBefore(now)) {
                out.add(new Unused(t.name(), t.owner(), a.lastWrite(), window));
            }
        }
        out.sort(java.util.Comparator.comparing(Unused::topic));
        return out;
    }

    /** P1Y, P6M, P30D or PT12H; null when absent or unreadable. */
    static Duration expectedEvery(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return Duration.parse(iso);
        } catch (DateTimeParseException e) {
            try {
                java.time.Period p = java.time.Period.parse(iso);
                return Duration.ofDays(p.getYears() * 365L + p.getMonths() * 31L + p.getDays());
            } catch (DateTimeParseException e2) {
                return null;
            }
        }
    }

    static String principalName(String principal) {
        String p = principal.startsWith("User:") ? principal.substring(5) : principal;
        return p.startsWith("CN=") ? p.substring(3) : p;
    }

    private static String key(String principal, String type, String pattern, String resource, String op) {
        return String.join("\u0000", principal, type.toLowerCase(Locale.ROOT), pattern.toLowerCase(Locale.ROOT),
                resource, op.toLowerCase(Locale.ROOT));
    }

    public static String driftMarkdown(DriftReport r, String cluster) {
        StringBuilder sb = new StringBuilder("<!-- castle-no-drift cluster=" + cluster + " -->\n");
        sb.append("### Castle no-drift: ").append(cluster).append("\n\n");
        if (r.clean()) {
            return sb.append("Every topic and ACL on the cluster is declared in Git.\n").toString();
        }
        sb.append("These exist on the cluster but no resource in Git declares them. Add them to a model, or remove them ")
                .append("from the cluster. Castle changes nothing by itself.\n");
        if (!r.unmanagedTopics().isEmpty()) {
            sb.append("\n**Topics**\n\n");
            r.unmanagedTopics().forEach(t -> sb.append("- `").append(t).append("`\n"));
        }
        if (!r.unmanagedAcls().isEmpty()) {
            sb.append("\n**ACLs**\n\n");
            r.unmanagedAcls().forEach(a -> sb.append("- `").append(a.principal()).append("`: ").append(a.operation())
                    .append(" on ").append(a.resourceType().toLowerCase(Locale.ROOT)).append(" `").append(a.resource())
                    .append("` (").append(a.patternType().toLowerCase(Locale.ROOT)).append(")\n"));
        }
        return sb.toString();
    }

    public static String unusedMarkdown(List<Unused> unused, String cluster, Instant now) {
        StringBuilder sb = new StringBuilder("<!-- castle-unused-resources cluster=" + cluster + " -->\n");
        sb.append("### Castle unused resources: ").append(cluster).append("\n\n");
        if (unused.isEmpty()) {
            return sb.append("No cleanup candidates.\n").toString();
        }
        sb.append("No writes and no active consumer within the window, and not in prod. Each is only a candidate: ")
                .append("if the topic is still needed, set `x-castle-activity.expectedEvery` on its channel. ")
                .append("To clean up, remove the channel from its model. Nothing is deleted automatically.\n\n");
        sb.append("| Topic | Owner | Last write | Window |\n|---|---|---|---|\n");
        for (Unused u : unused) {
            sb.append("| `").append(u.topic()).append("` | ").append(u.owner() == null ? "" : u.owner()).append(" | ")
                    .append(u.lastWrite() == null ? "never" : u.lastWrite().toString().substring(0, 10)).append(" | ")
                    .append(u.window().toDays()).append(" days |\n");
        }
        return sb.toString();
    }
}
