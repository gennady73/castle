package io.github.gennady73.castle.generate;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.model.Extensions;
import io.github.gennady73.castle.model.Pointers;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.snakeyaml.engine.v2.api.Dump;
import org.snakeyaml.engine.v2.api.DumpSettings;
import org.snakeyaml.engine.v2.common.FlowStyle;

/**
 * Strimzi target: a {@code KafkaTopic} for every topic the service writes and owns, and one
 * {@code KafkaUser} per principal with simple-authorization ACLs.
 *
 * <p>Settings ({@code generators.strimzi} in the profile):
 * <ul>
 * <li>{@code cluster} (required): value of the {@code strimzi.io/cluster} label;</li>
 * <li>{@code namespace}: written into metadata when set;</li>
 * <li>{@code apiVersion}: default {@code kafka.strimzi.io/v1} (Strimzi 0.49 and later; use
 * {@code kafka.strimzi.io/v1beta2} for older operators);</li>
 * <li>{@code authentication}: KafkaUser authentication type, default {@code tls};</li>
 * <li>{@code defaults.partitions}, {@code defaults.replicas}: used when the model sets none;</li>
 * <li>{@code ownerLabel}, {@code classificationLabel}: default {@code castle.io/owner} and
 * {@code castle.io/classification}, the labels {@code castle catalog build} reads;</li>
 * <li>{@code quotas}: off unless set. {@code true}, or {@code {environments: [test, prod],
 * headroom: 1.5}}, sets {@code spec.quotas} on each {@code KafkaUser} from the rates the model
 * declares (see {@link Quotas}).</li>
 * </ul>
 */
public final class StrimziGenerator implements Generator {

    public static final String DEFAULT_API_VERSION = "kafka.strimzi.io/v1";

    @Override
    public String target() {
        return "strimzi";
    }

    @Override
    public List<GeneratedFile> generate(GenerationInput in) {
        Map<String, Object> s = in.settings();
        String cluster = str(s, "cluster");
        if (cluster == null) {
            throw new IllegalArgumentException(
                    "generators.strimzi.cluster is missing in the profile: name the Strimzi Kafka cluster");
        }
        String namespace = str(s, "namespace");
        String apiVersion = Optional.ofNullable(str(s, "apiVersion")).orElse(DEFAULT_API_VERSION);
        String authentication = Optional.ofNullable(str(s, "authentication")).orElse("tls");
        Map<?, ?> defaults = s.get("defaults") instanceof Map<?, ?> d ? d : Map.of();
        String ownerLabel = Optional.ofNullable(str(s, "ownerLabel")).orElse("castle.io/owner");
        String classificationLabel = Optional.ofNullable(str(s, "classificationLabel")).orElse("castle.io/classification");

        Quotas quotas = Quotas.from(s.get("quotas"));
        CastleModel model = in.model();
        String owner = model.info().owner();
        List<GeneratedFile> files = new ArrayList<>();

        // Topics: those this service writes, unless the catalog says another team owns them.
        Set<String> sentChannels = new LinkedHashSet<>();
        for (CastleModel.Operation op : model.operations()) {
            if (op.isSend()) {
                sentChannels.add(op.channelId());
            }
        }
        for (CastleModel.Channel ch : model.channels()) {
            if (!sentChannels.contains(ch.id()) || ch.address() == null || ownedByAnotherTeam(in.catalog(), ch, owner)) {
                continue;
            }
            Map<String, Object> labels = new LinkedHashMap<>();
            labels.put("strimzi.io/cluster", cluster);
            if (owner != null) {
                labels.put(ownerLabel, owner);
            }
            if (ch.classification() != null) {
                labels.put(classificationLabel, ch.classification());
            }
            Map<String, Object> spec = new LinkedHashMap<>();
            String name = resourceName(ch.address());
            if (!name.equals(ch.address())) {
                spec.put("topicName", ch.address());
            }
            Map<String, Object> overrides = new TreeMap<>(ch.topicSettings());
            Object partitions = Optional.ofNullable(overrides.remove("partitions")).orElse(defaults.get("partitions"));
            Object replicas = Optional.ofNullable(overrides.remove("replicas")).orElse(defaults.get("replicas"));
            if (partitions != null) {
                spec.put("partitions", partitions);
            }
            if (replicas != null) {
                spec.put("replicas", replicas);
            }
            if (!overrides.isEmpty()) {
                Map<String, Object> config = new LinkedHashMap<>();
                overrides.forEach(config::put);
                spec.put("config", config);
            }
            Map<String, Object> topic = resource(apiVersion, "KafkaTopic", name, namespace, labels, spec);
            Map<String, Object> annotations = new TreeMap<>();
            Long peak = declaredPeak(model, ch);
            if (peak != null) {
                annotations.put(PEAK_ANNOTATION, String.valueOf(peak));
            }
            Object every = in.document() == null ? null
                    : in.document().at(Pointers.child(Pointers.child(ch.pointer(), "x-castle-activity"), "expectedEvery"));
            if (every instanceof String e && !e.isBlank()) {
                annotations.put(EXPECTED_EVERY_ANNOTATION, e);
            }
            if (!annotations.isEmpty()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> metadata = (Map<String, Object>) topic.get("metadata");
                metadata.put("annotations", annotations);
            }
            files.add(new GeneratedFile("topics/" + name + ".yaml", yaml(topic)));
        }

        // Users: one per principal, with the ACLs its operations need.
        Map<String, List<Map<String, Object>>> aclsByPrincipal = new TreeMap<>();
        for (CastleModel.Operation op : model.operations()) {
            if (op.principal() == null) {
                continue;
            }
            Optional<CastleModel.Channel> ch = model.channel(op.channelId());
            if (ch.isEmpty() || ch.get().address() == null) {
                continue;
            }
            List<Map<String, Object>> acls = aclsByPrincipal.computeIfAbsent(op.principal(), k -> new ArrayList<>());
            if (op.isSend()) {
                addAcl(acls, "topic", ch.get().address(), "literal", List.of("Write", "Describe"));
            } else if (op.isReceive()) {
                addAcl(acls, "topic", ch.get().address(), "literal", List.of("Read", "Describe"));
                String group = groupOf(in, op);
                addAcl(acls, "group", group, "literal", List.of("Read"));
            }
        }
        aclsByPrincipal.forEach((principal, acls) -> {
            Map<String, Object> labels = new LinkedHashMap<>();
            labels.put("strimzi.io/cluster", cluster);
            if (owner != null) {
                labels.put(ownerLabel, owner);
            }
            Map<String, Object> spec = new LinkedHashMap<>();
            if (!"none".equals(authentication)) {
                spec.put("authentication", Map.of("type", authentication));
            }
            Map<String, Object> authorization = new LinkedHashMap<>();
            authorization.put("type", "simple");
            authorization.put("acls", acls);
            spec.put("authorization", authorization);
            String note = "";
            if (quotas.applies(model.info().environment())) {
                Quotas.Result q = quotas.forPrincipal(model, principal, in.assumedRates());
                if (!q.values().isEmpty()) {
                    spec.put("quotas", q.values());
                }
                note = q.notes().stream().map(n -> "# " + n + "\n").reduce("", String::concat);
            }
            String name = resourceName(principal);
            String content = yaml(resource(apiVersion, "KafkaUser", name, namespace, labels, spec));
            int afterHeader = content.indexOf('\n') + 1;
            files.add(new GeneratedFile("users/" + name + ".yaml",
                    content.substring(0, afterHeader) + note + content.substring(afterHeader)));
        });
        return files;
    }

    /** Annotation with the topic's declared peak write load, read back by {@code castle catalog build}. */
    public static final String PEAK_ANNOTATION = "castle.io/peak-bytes-per-second";

    /**
     * Annotation from the channel's {@code x-castle-activity.expectedEvery} (ISO-8601, such as P1Y):
     * a topic used this rarely by design, which {@code unused-resources} leaves alone until then.
     */
    public static final String EXPECTED_EVERY_ANNOTATION = "castle.io/expected-every";

    /**
     * The peak write load the model declares on a topic, summed over its {@code send} operations,
     * rounded up; null when any of them lacks rates, since a partial sum would understate it.
     */
    static Long declaredPeak(CastleModel model, CastleModel.Channel ch) {
        double total = 0;
        boolean any = false;
        for (CastleModel.Operation op : model.operations()) {
            if (op.isSend() && ch.id().equals(op.channelId())) {
                Double b = Quotas.peakBytes(op);
                if (b == null) {
                    return null;
                }
                total += b;
                any = true;
            }
        }
        return any ? (long) Math.ceil(total) : null;
    }

    static boolean ownedByAnotherTeam(Catalog catalog, CastleModel.Channel ch, String owner) {
        if (catalog == null) {
            return false;
        }
        return catalog.topic(ch.address()).map(t -> t.owner() != null && !t.owner().equals(owner)).orElse(false);
    }

    private static String groupOf(GenerationInput in, CastleModel.Operation op) {
        Object g = in.document() == null ? null
                : in.document().at(Pointers.child(Pointers.child(op.pointer(), Extensions.ACCESS), "group"));
        return g instanceof String s && !s.isBlank() ? s : op.principal();
    }

    /** Merges operations into an existing ACL for the same resource, so each resource appears once. */
    private static void addAcl(List<Map<String, Object>> acls, String type, String name, String pattern,
            List<String> operations) {
        for (Map<String, Object> acl : acls) {
            @SuppressWarnings("unchecked")
            Map<String, Object> r = (Map<String, Object>) acl.get("resource");
            if (type.equals(r.get("type")) && name.equals(r.get("name"))) {
                @SuppressWarnings("unchecked")
                List<String> ops = (List<String>) acl.get("operations");
                for (String o : operations) {
                    if (!ops.contains(o)) {
                        ops.add(o);
                    }
                }
                ops.sort(null);
                return;
            }
        }
        Map<String, Object> resource = new LinkedHashMap<>();
        resource.put("type", type);
        resource.put("name", name);
        resource.put("patternType", pattern);
        Map<String, Object> acl = new LinkedHashMap<>();
        acl.put("resource", resource);
        List<String> ops = new ArrayList<>(operations);
        ops.sort(null);
        acl.put("operations", ops);
        acls.add(acl);
    }

    private static Map<String, Object> resource(String apiVersion, String kind, String name, String namespace,
            Map<String, Object> labels, Map<String, Object> spec) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("name", name);
        if (namespace != null) {
            metadata.put("namespace", namespace);
        }
        metadata.put("labels", labels);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("apiVersion", apiVersion);
        r.put("kind", kind);
        r.put("metadata", metadata);
        r.put("spec", spec);
        return r;
    }

    /**
     * A Kubernetes resource name for a topic or principal: lower case, with characters outside
     * {@code [a-z0-9.-]} turned into {@code -}. When it differs from the topic name, the topic
     * keeps its real name in {@code spec.topicName}.
     */
    static String resourceName(String s) {
        String n = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9.-]", "-").replaceAll("^[^a-z0-9]+|[^a-z0-9]+$", "");
        return n.isEmpty() ? "unnamed" : n.length() > 253 ? n.substring(0, 253) : n;
    }

    private static String yaml(Map<String, Object> doc) {
        DumpSettings settings = DumpSettings.builder().setDefaultFlowStyle(FlowStyle.BLOCK).setIndent(2)
                .setIndicatorIndent(2).setIndentWithIndicator(true).build();
        return "# Generated by castle generate --target strimzi. Do not edit; change the model instead.\n"
                + new Dump(settings).dumpToString(doc);
    }

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : v.toString();
    }
}
