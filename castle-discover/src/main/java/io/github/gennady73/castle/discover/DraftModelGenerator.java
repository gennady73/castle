package io.github.gennady73.castle.discover;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Turns what a dev or staging cluster shows about one service into a draft AsyncAPI 3.0 model
 * (ADR 0009). The draft is a baseline, not a request: owner, purpose and classification are left
 * out on purpose, so the check fails until a person fills them in.
 */
public final class DraftModelGenerator {

    /** Environment names discovery refuses to read. Production facts come from Git, not a live cluster. */
    public static final Set<String> PRODUCTION_NAMES = Set.of("prod", "production", "prd", "live");

    /** What to draft. {@code produces} and {@code consumes} add topics the ACLs do not show. */
    public record Request(String title, String principal, String sourceEnvironment, String targetEnvironment,
            List<String> produces, List<String> consumes) {
    }

    /** The draft text and what a person should know about it. */
    public record Draft(String yaml, List<String> warnings, int channels, int operations) {
    }

    private static final Pattern PLAIN = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_./-]*");

    private DraftModelGenerator() {
    }

    public static boolean isProduction(String environment) {
        return environment != null && PRODUCTION_NAMES.contains(environment.toLowerCase(Locale.ROOT));
    }

    public static Draft generate(Request req, ClusterView cluster, RegistryView registry) throws Exception {
        if (isProduction(req.sourceEnvironment())) {
            throw new IllegalArgumentException("castle discover reads only dev or staging clusters, not '"
                    + req.sourceEnvironment() + "'. Production is described by Git (ADR 0009).");
        }
        List<String> warnings = new ArrayList<>();
        Map<String, ClusterView.TopicInfo> topics = new TreeMap<>();
        cluster.topics().forEach(t -> topics.put(t.name(), t));

        // topic -> {send, receive}
        Map<String, Set<String>> use = new TreeMap<>();
        String principal = normalisePrincipal(req.principal());
        for (ClusterView.AclInfo acl : cluster.acls()) {
            if (!"TOPIC".equals(acl.resourceType()) || !principal.equals(normalisePrincipal(acl.principal()))) {
                continue;
            }
            if ("DENY".equals(acl.permission())) {
                warnings.add("Ignored a DENY ACL on " + acl.resourceName() + " (" + acl.operation() + ")");
                continue;
            }
            List<String> actions = switch (acl.operation()) {
                case "READ" -> List.of("receive");
                case "WRITE" -> List.of("send");
                case "ALL" -> List.of("send", "receive");
                default -> List.of();
            };
            if (actions.isEmpty()) {
                continue;
            }
            List<String> matched = match(acl, topics.keySet());
            if (!"LITERAL".equals(acl.patternType()) || "*".equals(acl.resourceName())) {
                warnings.add("The " + acl.patternType().toLowerCase(Locale.ROOT) + " ACL '" + acl.resourceName()
                        + "' matched " + matched.size() + " topic(s). Remove the ones this service does not use.");
            } else if (matched.isEmpty()) {
                warnings.add("An ACL names topic '" + acl.resourceName() + "', which does not exist on the cluster");
            }
            for (String t : matched) {
                use.computeIfAbsent(t, k -> new LinkedHashSet<>()).addAll(actions);
            }
        }
        for (String t : req.produces()) {
            addExplicit(use, topics, t, "send", warnings);
        }
        for (String t : req.consumes()) {
            addExplicit(use, topics, t, "receive", warnings);
        }
        warnings.addAll(cluster.warnings());
        if (use.isEmpty()) {
            warnings.add("No topics found for " + req.principal()
                    + ". Check the principal, or name topics with --produces and --consumes.");
        }

        Set<String> subjects = new LinkedHashSet<>(registry.subjects());
        Map<String, String> channelIds = channelIds(use.keySet());
        StringBuilder y = new StringBuilder();
        y.append("# Draft made by castle discover from the '").append(req.sourceEnvironment())
                .append("' cluster, as a baseline for promotion.\n");
        y.append("# It is not a request yet: fill in every TODO, remove what the service does not need,\n");
        y.append("# then run castle check. The check fails until owner, purpose and classification are set.\n");
        y.append("# yaml-language-server: $schema=https://raw.githubusercontent.com/gennady73/castle/main/schema/castle-model.schema.json\n");
        y.append("asyncapi: 3.0.0\n");
        y.append("info:\n");
        y.append("  title: ").append(scalar(req.title())).append('\n');
        y.append("  version: 0.1.0\n");
        y.append("  # TODO x-castle-owner: the team that owns this service\n");
        y.append("  x-castle-environment: ").append(scalar(req.targetEnvironment())).append('\n');
        y.append("channels:");
        if (use.isEmpty()) {
            y.append(" {}");
        }
        y.append('\n');
        for (String topic : use.keySet()) {
            String id = channelIds.get(topic);
            ClusterView.TopicInfo info = topics.get(topic);
            boolean sends = use.get(topic).contains("send");
            y.append("  ").append(id).append(":\n");
            y.append("    address: ").append(scalar(topic)).append('\n');
            if (sends) {
                y.append("    # TODO x-castle-purpose: what one event on this topic means\n");
                y.append("    # TODO x-castle-classification: public, internal, sensitive or secret\n");
                Map<String, Object> overrides = overrides(info);
                if (!overrides.isEmpty()) {
                    y.append("    x-castle-overrides:\n");
                    overrides.forEach((k, v) -> y.append("      ").append(scalar(k)).append(": ")
                            .append(v instanceof String s ? scalar(s) : v).append('\n'));
                }
            }
            y.append("    messages:\n");
            y.append("      ").append(id).append(":\n");
            String subject = topic + "-value";
            Optional<String> type = subjects.contains(subject) ? registry.latestSchemaType(subject) : Optional.empty();
            if (type.isPresent()) {
                y.append("        payload:\n");
                y.append("          schemaFormat: ").append(schemaFormat(type.get())).append('\n');
                y.append("          schema:\n");
                y.append("            $ref: ").append(scalar(registry.latestSchemaUrl(subject))).append('\n');
            } else {
                y.append("        # TODO payload: no subject '").append(subject)
                        .append("' in the registry, so describe the payload here\n");
                y.append("        name: ").append(id).append('\n');
            }
        }
        y.append("operations:");
        int ops = use.values().stream().mapToInt(Set::size).sum();
        if (ops == 0) {
            y.append(" {}");
        }
        y.append('\n');
        String access = principal.startsWith("User:") ? principal.substring(5) : principal;
        for (Map.Entry<String, Set<String>> e : use.entrySet()) {
            String id = channelIds.get(e.getKey());
            for (String action : List.of("send", "receive")) {
                if (!e.getValue().contains(action)) {
                    continue;
                }
                y.append("  ").append(action.equals("send") ? "publish" : "consume").append(capitalise(id)).append(":\n");
                y.append("    action: ").append(action).append('\n');
                y.append("    channel:\n");
                y.append("      $ref: '#/channels/").append(id).append("'\n");
                y.append("    # TODO x-castle-rates: { messagesPerSecond: ... }\n");
                y.append("    x-castle-access:\n");
                y.append("      principal: ").append(scalar(access)).append('\n');
            }
        }
        return new Draft(y.toString(), warnings, use.size(), ops);
    }

    private static void addExplicit(Map<String, Set<String>> use, Map<String, ClusterView.TopicInfo> topics,
            String topic, String action, List<String> warnings) {
        if (!topics.containsKey(topic)) {
            warnings.add("Topic '" + topic + "' was named on the command line but does not exist on the cluster");
            return;
        }
        use.computeIfAbsent(topic, k -> new LinkedHashSet<>()).add(action);
    }

    private static List<String> match(ClusterView.AclInfo acl, Set<String> names) {
        String r = acl.resourceName();
        return names.stream().filter(n -> switch (acl.patternType()) {
            case "LITERAL" -> r.equals("*") || r.equals(n);
            case "PREFIXED" -> n.startsWith(r);
            default -> false;
        }).toList();
    }

    /** Partitions and replicas always; topic settings that differ from the broker default. */
    private static Map<String, Object> overrides(ClusterView.TopicInfo info) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (info == null) {
            return out;
        }
        out.put("partitions", info.partitions());
        out.put("replicas", info.replicas());
        info.nonDefaultConfigs().forEach((k, v) -> out.put(k, number(v)));
        return out;
    }

    private static Object number(String v) {
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            return v;
        }
    }

    static Map<String, String> channelIds(Set<String> topics) {
        Map<String, String> out = new LinkedHashMap<>();
        Set<String> used = new LinkedHashSet<>();
        for (String t : topics) {
            String base = camel(t);
            String id = base;
            for (int i = 2; !used.add(id); i++) {
                id = base + i;
            }
            out.put(t, id);
        }
        return out;
    }

    private static String camel(String topic) {
        StringBuilder sb = new StringBuilder();
        for (String part : topic.split("[^A-Za-z0-9]+")) {
            if (part.isEmpty()) {
                continue;
            }
            sb.append(sb.isEmpty() ? part.substring(0, 1).toLowerCase(Locale.ROOT) : part.substring(0, 1).toUpperCase(Locale.ROOT))
                    .append(part.substring(1));
        }
        String s = sb.isEmpty() ? "topic" : sb.toString();
        return Character.isDigit(s.charAt(0)) ? "t" + s : s;
    }

    private static String capitalise(String s) {
        return s.substring(0, 1).toUpperCase(Locale.ROOT) + s.substring(1);
    }

    private static String schemaFormat(String type) {
        return switch (type.toUpperCase(Locale.ROOT)) {
            case "JSON" -> "application/schema+json;version=draft-07";
            case "PROTOBUF" -> "application/vnd.google.protobuf;version=3";
            default -> "application/vnd.apache.avro;version=1.9.0";
        };
    }

    static String normalisePrincipal(String p) {
        return p.contains(":") ? p : "User:" + p;
    }

    /** A YAML scalar, quoted when plain style would be read differently. */
    static String scalar(String s) {
        if (PLAIN.matcher(s).matches() && !s.matches("(?i)true|false|yes|no|on|off|null|~|[-+]?[0-9.]+(e[-+]?[0-9]+)?")) {
            return s;
        }
        return "'" + s.replace("'", "''") + "'";
    }
}
