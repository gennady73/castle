package io.github.gennady73.castle.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.model.ModelDocument;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The value schemas a model puts in the registry: one subject {@code <topic>-value} for each topic
 * the service writes and owns. The registry generator registers them; the
 * {@code schema-compatible} control tests them first. A schema referenced by URL is already in a
 * registry and is left out.
 */
public final class Subjects {

    private static final ObjectMapper JSON = new ObjectMapper();

    private Subjects() {
    }

    /**
     * One subject.
     *
     * @param body the Confluent-compatible request body: {@code {"schemaType":..,"schema":..}}
     * @param pointer the message, for findings
     */
    public record Subject(String name, String topic, String schemaType, String body, String pointer) {
    }

    /** A message whose schema can't be read; the generator stops on it, the check reports it. */
    public record Problem(String message, String pointer) {
    }

    public record Result(List<Subject> subjects, List<Problem> problems) {
    }

    public static Result of(CastleModel model, ModelDocument doc, Catalog catalog, Path modelDir) {
        Set<String> sent = new LinkedHashSet<>();
        model.operations().stream().filter(CastleModel.Operation::isSend).forEach(op -> sent.add(op.channelId()));
        List<Subject> subjects = new ArrayList<>();
        List<Problem> problems = new ArrayList<>();
        for (CastleModel.Channel ch : model.channels()) {
            if (!sent.contains(ch.id()) || ch.address() == null || ownedByAnotherTeam(catalog, ch, model.info().owner())) {
                continue;
            }
            List<CastleModel.Message> withPayload = ch.messages().stream().filter(CastleModel.Message::hasPayload).toList();
            if (withPayload.size() > 1) {
                problems.add(new Problem("Channel '" + ch.id() + "' has " + withPayload.size()
                        + " messages with payloads, but subject " + ch.address()
                        + "-value holds one schema. Give each message type its own topic.", ch.pointer()));
                continue;
            }
            for (CastleModel.Message m : withPayload) {
                try {
                    schemaOf(doc, modelDir, m).ifPresent(s -> subjects.add(new Subject(ch.address() + "-value",
                            ch.address(), s[0], body(s[0], s[1]), m.pointer())));
                } catch (IllegalArgumentException | UncheckedIOException e) {
                    problems.add(new Problem(e.getMessage(), m.pointer()));
                }
            }
        }
        return new Result(List.copyOf(subjects), List.copyOf(problems));
    }

    static boolean ownedByAnotherTeam(Catalog catalog, CastleModel.Channel ch, String owner) {
        if (catalog == null) {
            return false;
        }
        return catalog.topic(ch.address()).map(t -> t.owner() != null && !t.owner().equals(owner)).orElse(false);
    }

    /** {type, text}, or empty for a schema already in a registry or no schema object. */
    private static Optional<String[]> schemaOf(ModelDocument doc, Path modelDir, CastleModel.Message m) {
        String ref = m.schemaRef();
        if (ref != null && (ref.startsWith("http://") || ref.startsWith("https://"))) {
            return Optional.empty();
        }
        if (ref != null && !ref.startsWith("#")) {
            if (ref.contains("#")) {
                throw new IllegalArgumentException("Schema reference '" + ref + "' points into a file; "
                        + "reference a whole schema file so it can be registered");
            }
            if (modelDir == null) {
                throw new IllegalArgumentException("Schema reference '" + ref + "' is relative, but the model's directory is unknown");
            }
            Path file = modelDir.resolve(ref).normalize();
            try {
                return Optional.of(new String[] {type(m.schemaFormat(), ref), Files.readString(file)});
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read schema " + file + " for message '" + m.id() + "'", e);
            }
        }
        // Inline, or a local '#/...' reference: payload.schema under a schemaFormat, or the payload itself.
        Object payload = payloadOf(doc, m);
        if (!(payload instanceof Map<?, ?> p)) {
            return Optional.empty();
        }
        Object schema = p.containsKey("schemaFormat") ? p.get("schema") : p;
        if (schema instanceof Map<?, ?> sm && sm.get("$ref") instanceof String local && local.startsWith("#")) {
            schema = doc.at(local.substring(1));
        }
        if (!(schema instanceof Map<?, ?>)) {
            return Optional.empty();
        }
        try {
            return Optional.of(new String[] {type(m.schemaFormat(), null), JSON.writeValueAsString(schema)});
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The message's payload, following a message given as {@code $ref: '#/components/messages/x'}. */
    private static Object payloadOf(ModelDocument doc, CastleModel.Message m) {
        if (doc == null) {
            return null;
        }
        Object msg = doc.at(m.pointer());
        if (msg instanceof Map<?, ?> mm && mm.get("$ref") instanceof String ref && ref.startsWith("#")) {
            msg = doc.at(ref.substring(1));
        }
        return msg instanceof Map<?, ?> mm ? mm.get("payload") : null;
    }

    public static String type(String schemaFormat, String ref) {
        String f = schemaFormat == null ? "" : schemaFormat.toLowerCase(Locale.ROOT);
        String r = ref == null ? "" : ref.toLowerCase(Locale.ROOT);
        if (f.contains("avro") || r.endsWith(".avsc")) {
            return "AVRO";
        }
        if (f.contains("protobuf") || r.endsWith(".proto")) {
            return "PROTOBUF";
        }
        return "JSON";
    }

    private static String body(String type, String text) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("schemaType", type);
        b.put("schema", type.equals("PROTOBUF") ? text : compact(text));
        try {
            return JSON.writeValueAsString(b);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Avro and JSON schemas are sent as compact JSON, so formatting changes don't make new versions. */
    private static String compact(String text) {
        try {
            return JSON.writeValueAsString(JSON.readTree(text));
        } catch (IOException e) {
            throw new IllegalArgumentException("Schema is not valid JSON: " + e.getMessage(), e);
        }
    }
}
