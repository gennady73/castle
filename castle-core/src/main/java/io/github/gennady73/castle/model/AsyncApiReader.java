package io.github.gennady73.castle.model;

import static io.github.gennady73.castle.model.Pointers.child;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads an AsyncAPI 3.x document with Castle extensions into a {@link CastleModel}. Structural
 * problems are collected as findings instead of thrown, so a half-written model still yields
 * as much information as possible.
 */
public final class AsyncApiReader {

    private final ModelDocument doc;
    private final List<Finding> findings = new ArrayList<>();

    private AsyncApiReader(ModelDocument doc) {
        this.doc = doc;
    }

    public record Result(CastleModel model, List<Finding> findings) {
        public boolean valid() {
            return findings.isEmpty();
        }
    }

    public static Result read(ModelDocument doc) {
        AsyncApiReader reader = new AsyncApiReader(doc);
        CastleModel model = reader.readModel();
        return new Result(model, List.copyOf(reader.findings));
    }

    public static Result read(String text) {
        return read(YamlLoader.load(text));
    }

    private CastleModel readModel() {
        Map<String, Object> root = map(doc.root(), "");
        String version = string(root, "asyncapi", "");
        if (version == null) {
            problem("The model must declare 'asyncapi' with a 3.x version", "");
        } else if (!version.startsWith("3.")) {
            problem("Only AsyncAPI 3.x is supported in phase 1, found " + version, "/asyncapi");
        }

        Map<String, Object> infoMap = map(root.get("info"), "/info");
        if (root.get("info") == null) {
            problem("The model must have an 'info' section", "");
        }
        Integer level = null;
        Object rawLevel = infoMap.get(Extensions.LEVEL);
        if (rawLevel instanceof Number n) {
            level = n.intValue();
            if (level < 0 || level > 5) {
                problem("x-castle-level must be between 0 and 5", child("/info", Extensions.LEVEL));
            }
        } else if (rawLevel != null) {
            problem("x-castle-level must be a number between 0 and 5", child("/info", Extensions.LEVEL));
        }
        CastleModel.Info info = new CastleModel.Info(
                string(infoMap, "title", "/info"),
                string(infoMap, "version", "/info"),
                string(infoMap, Extensions.OWNER, "/info"),
                string(infoMap, Extensions.ENVIRONMENT, "/info"),
                level,
                "/info");

        List<CastleModel.Channel> channels = new ArrayList<>();
        Map<String, Object> channelMap = map(root.get("channels"), "/channels");
        for (Map.Entry<String, Object> e : channelMap.entrySet()) {
            channels.add(readChannel(e.getKey(), e.getValue(), root));
        }

        List<CastleModel.Operation> operations = new ArrayList<>();
        Map<String, Object> operationMap = map(root.get("operations"), "/operations");
        for (Map.Entry<String, Object> e : operationMap.entrySet()) {
            operations.add(readOperation(e.getKey(), e.getValue(), channelMap));
        }

        return new CastleModel(version, info, List.copyOf(channels), List.copyOf(operations), Canonical.hash(doc.root()));
    }

    private CastleModel.Channel readChannel(String id, Object raw, Map<String, Object> root) {
        String pointer = child("/channels", id);
        Map<String, Object> ch = map(raw, pointer);
        String address = string(ch, "address", pointer);
        if (address == null) {
            problem("Channel '" + id + "' has no address (the topic name)", pointer);
        }
        Map<String, Object> settings = new LinkedHashMap<>();
        Map<String, String> settingPointers = new LinkedHashMap<>();
        readKafkaBinding(ch, pointer, settings, settingPointers);
        String overridesPointer = child(pointer, Extensions.OVERRIDES);
        map(ch.get(Extensions.OVERRIDES), overridesPointer).forEach((k, v) -> {
            settings.put(k, v);
            settingPointers.put(k, child(overridesPointer, k));
        });
        List<CastleModel.Message> messages = new ArrayList<>();
        String messagesPointer = child(pointer, "messages");
        for (Map.Entry<String, Object> m : map(ch.get("messages"), messagesPointer).entrySet()) {
            messages.add(readMessage(m.getKey(), m.getValue(), child(messagesPointer, m.getKey()), root));
        }
        return new CastleModel.Channel(
                id,
                address,
                string(ch, Extensions.PURPOSE, pointer),
                string(ch, Extensions.CLASSIFICATION, pointer),
                settings,
                settingPointers,
                List.copyOf(messages),
                pointer);
    }

    /**
     * The standard Kafka channel binding: {@code partitions}, {@code replicas} and
     * {@code topicConfiguration}. A list value such as {@code cleanup.policy: [delete, compact]}
     * becomes Kafka's comma-separated form.
     */
    private void readKafkaBinding(Map<String, Object> ch, String channelPointer, Map<String, Object> settings,
            Map<String, String> pointers) {
        String bindingsPointer = child(channelPointer, "bindings");
        String kafkaPointer = child(bindingsPointer, "kafka");
        Map<String, Object> kafka = map(map(ch.get("bindings"), bindingsPointer).get("kafka"), kafkaPointer);
        for (String key : List.of("partitions", "replicas")) {
            if (kafka.get(key) != null) {
                settings.put(key, kafka.get(key));
                pointers.put(key, child(kafkaPointer, key));
            }
        }
        String configPointer = child(kafkaPointer, "topicConfiguration");
        map(kafka.get("topicConfiguration"), configPointer).forEach((k, v) -> {
            settings.put(k, v instanceof List<?> l ? String.join(",", l.stream().map(String::valueOf).toList()) : v);
            pointers.put(k, child(configPointer, k));
        });
    }

    private CastleModel.Message readMessage(String id, Object raw, String pointer, Map<String, Object> root) {
        Map<String, Object> msg = map(raw, pointer);
        String ref = msg.get("$ref") instanceof String s ? s : null;
        if (ref != null) {
            Object target = ref.startsWith("#") ? doc.at(ref.substring(1)) : null;
            if (ref.startsWith("#") && target == null) {
                problem("Message reference '" + ref + "' does not resolve", child(pointer, "$ref"));
            }
            msg = target instanceof Map<?, ?> ? castMap(target) : Map.of();
        }
        Object payload = msg.get("payload");
        String schemaFormat = null;
        String schemaRef = null;
        if (payload instanceof Map<?, ?> p) {
            Map<String, Object> pm = castMap(p);
            schemaFormat = pm.get("schemaFormat") instanceof String s ? s : null;
            Object schema = pm.get("schema");
            if (schema instanceof Map<?, ?> sm && sm.get("$ref") instanceof String s) {
                schemaRef = s;
            } else if (pm.get("$ref") instanceof String s) {
                schemaRef = s;
            }
        }
        return new CastleModel.Message(id, schemaFormat, schemaRef, payload != null, hasKey(msg), pointer);
    }

    private boolean hasKey(Map<String, Object> msg) {
        if (msg.get("bindings") instanceof Map<?, ?> b && resolve(b).get("kafka") instanceof Map<?, ?> kafka
                && kafka.get("key") != null) {
            return true;
        }
        return msg.get("traits") instanceof List<?> traits && traits.stream()
                .anyMatch(t -> t instanceof Map<?, ?> trait && hasKey(withoutTraits(resolve(trait))));
    }

    /** The object itself, or what its local {@code $ref} points at; empty when that does not resolve. */
    private Map<String, Object> resolve(Map<?, ?> raw) {
        if (raw.get("$ref") instanceof String ref) {
            return ref.startsWith("#") && doc.at(ref.substring(1)) instanceof Map<?, ?> target ? castMap(target) : Map.of();
        }
        return castMap(raw);
    }

    /** A trait has no traits of its own in AsyncAPI; dropping them also stops a reference loop. */
    private static Map<String, Object> withoutTraits(Map<String, Object> trait) {
        Map<String, Object> out = new LinkedHashMap<>(trait);
        out.remove("traits");
        return out;
    }

    private CastleModel.Operation readOperation(String id, Object raw, Map<String, Object> channelMap) {
        String pointer = child("/operations", id);
        Map<String, Object> op = map(raw, pointer);
        String action = string(op, "action", pointer);
        if (action == null) {
            problem("Operation '" + id + "' has no action (send or receive)", pointer);
        } else if (!action.equals("send") && !action.equals("receive")) {
            problem("Operation '" + id + "' action must be send or receive, found " + action, child(pointer, "action"));
        }
        String channelId = null;
        Map<String, Object> channelRef = map(op.get("channel"), child(pointer, "channel"));
        Object ref = channelRef.get("$ref");
        if (ref instanceof String s && s.startsWith("#/channels/")) {
            channelId = Pointers.unescape(s.substring("#/channels/".length()));
            if (!channelMap.containsKey(channelId)) {
                problem("Operation '" + id + "' refers to unknown channel '" + channelId + "'", child(child(pointer, "channel"), "$ref"));
            }
        } else {
            problem("Operation '" + id + "' must refer to a channel with $ref: '#/channels/<id>'", pointer);
        }
        Map<String, Object> access = map(op.get(Extensions.ACCESS), child(pointer, Extensions.ACCESS));
        return new CastleModel.Operation(
                id,
                action,
                channelId,
                new LinkedHashMap<>(map(op.get(Extensions.RATES), child(pointer, Extensions.RATES))),
                access.get("principal") instanceof String s ? s : null,
                access.get("group") instanceof String g ? g : null,
                pointer);
    }

    private void problem(String message, String pointer) {
        findings.add(new Finding(message, pointer, doc.rangeOf(pointer)));
    }

    private Map<String, Object> map(Object raw, String pointer) {
        if (raw == null) {
            return Map.of();
        }
        if (raw instanceof Map<?, ?> m) {
            return castMap(m);
        }
        problem("Expected an object here", pointer);
        return Map.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object m) {
        return (Map<String, Object>) m;
    }

    private String string(Map<String, Object> map, String key, String parentPointer) {
        Object v = map.get(key);
        if (v == null) {
            return null;
        }
        if (v instanceof String s) {
            return s.isBlank() ? null : s;
        }
        if (v instanceof Number || v instanceof Boolean) {
            return String.valueOf(v);
        }
        problem("Expected text for '" + key + "'", child(parentPointer, key));
        return null;
    }
}
