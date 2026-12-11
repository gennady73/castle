package io.github.gennady73.castle.generate;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.model.Pointers;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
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
import org.snakeyaml.engine.v2.common.ScalarStyle;

/**
 * Schema registration target (ADR 0012): registers the value schema of every topic the service
 * writes and owns, under the subject {@code <topic>-value}, through the Confluent-compatible API
 * that Confluent Schema Registry serves and Apicurio serves under {@code /apis/ccompat/v7}.
 *
 * <p>It writes two resources for GitOps: a {@code ConfigMap} holding one request body per
 * subject, and a {@code Job} that posts them. The registry itself enforces compatibility, so an
 * incompatible change fails the Job and, under Argo CD, the sync. Registering the same schema
 * again is a no-op in the registry.
 *
 * <p>Schemas come from a local file the message references ({@code payload.schema.$ref:
 * ./x.avsc}) or from the inline payload. A schema referenced by URL is already in a registry and
 * is skipped. Settings ({@code generators.registry} in the profile):
 * <ul>
 * <li>{@code url} (required): the Confluent-compatible API root;</li>
 * <li>{@code namespace}: written into metadata when set;</li>
 * <li>{@code image}: the Job's image, which needs {@code sh} and {@code curl}; default
 * {@value #DEFAULT_IMAGE};</li>
 * <li>{@code authSecret}: a Secret with keys {@code username} and {@code password} for basic
 * authentication;</li>
 * <li>{@code runAsUser}: a non-root UID for the Job, which also sets {@code runAsNonRoot}. Needed
 * on Kubernetes with Pod Security "restricted"; leave it out on OpenShift, whose restricted SCC
 * assigns one;</li>
 * <li>{@code argocdHook}: default true; the Job runs as an Argo CD Sync hook, recreated on each
 * sync, after the ConfigMap (sync wave -1).</li>
 * </ul>
 */
public final class RegistryGenerator implements Generator {

    public static final String DEFAULT_IMAGE = "registry.access.redhat.com/ubi9/ubi-minimal:latest";

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Posts every body in /schemas and prints the registry's answer. A refusal (HTTP 4xx other
     * than 408 and 429, such as 409 for an incompatible change) exits 3, which the Job's pod
     * failure policy treats as final: retrying cannot help. Other failures exit 1 and are retried.
     * Everything goes to stdout, so the error and the registry's reason don't interleave.
     */
    static final String SCRIPT = """
            set -eu
            cfg=/tmp/curl.cfg
            : > "$cfg"
            if [ -n "${CASTLE_REGISTRY_USER:-}" ]; then
              printf 'user = "%s:%s"\\n' "$CASTLE_REGISTRY_USER" "$CASTLE_REGISTRY_PASSWORD" > "$cfg"
            fi
            for f in /schemas/*.json; do
              subject=$(basename "$f" .json)
              echo "registering $subject"
              if ! code=$(curl -sS -K "$cfg" -o /tmp/answer -w '%{http_code}' -X POST \\
                  -H 'Content-Type: application/vnd.schemaregistry.v1+json' \\
                  --data-binary @"$f" "$CASTLE_REGISTRY_URL/subjects/$subject/versions" 2>&1); then
                echo "cannot reach the registry: $code"
                exit 1
              fi
              cat /tmp/answer
              echo
              case "$code" in
                2??) ;;
                408|429) echo "HTTP $code for $subject: will retry"; exit 1 ;;
                4??) echo "HTTP $code for $subject: the registry refused it, retrying will not help"; exit 3 ;;
                *) echo "HTTP $code for $subject: will retry"; exit 1 ;;
              esac
            done
            """;

    @Override
    public String target() {
        return "registry";
    }

    @Override
    public List<GeneratedFile> generate(GenerationInput in) {
        Map<String, Object> s = in.settings();
        String url = str(s, "url");
        if (url == null) {
            throw new IllegalArgumentException(
                    "generators.registry.url is missing in the profile: the schema registry's Confluent-compatible API root");
        }
        url = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        String namespace = str(s, "namespace");
        String image = Optional.ofNullable(str(s, "image")).orElse(DEFAULT_IMAGE);
        String authSecret = str(s, "authSecret");
        boolean hook = !"false".equals(str(s, "argocdHook"));

        CastleModel model = in.model();
        String service = StrimziGenerator.resourceName(Optional.ofNullable(model.info().title()).orElse("service"));

        Set<String> sent = new LinkedHashSet<>();
        model.operations().stream().filter(CastleModel.Operation::isSend).forEach(op -> sent.add(op.channelId()));
        Map<String, String> bodies = new TreeMap<>();
        for (CastleModel.Channel ch : model.channels()) {
            if (!sent.contains(ch.id()) || ch.address() == null
                    || StrimziGenerator.ownedByAnotherTeam(in.catalog(), ch, model.info().owner())) {
                continue;
            }
            List<CastleModel.Message> withPayload = ch.messages().stream().filter(CastleModel.Message::hasPayload).toList();
            if (withPayload.size() > 1) {
                throw new IllegalArgumentException("Channel '" + ch.id() + "' has " + withPayload.size()
                        + " messages with payloads, but subject " + ch.address()
                        + "-value holds one schema. Give each message type its own topic.");
            }
            for (CastleModel.Message m : withPayload) {
                schemaOf(in, m).ifPresent(schema -> bodies.put(ch.address() + "-value", body(schema)));
            }
        }
        if (bodies.isEmpty()) {
            return List.of();
        }

        String hash = sha256(String.join("\n", bodies.values()) + "\n" + url).substring(0, 8);
        String configMap = "castle-schemas-" + service;

        Map<String, Object> cmMeta = metadata(configMap, namespace, service);
        if (hook) {
            cmMeta.put("annotations", m("argocd.argoproj.io/sync-wave", "-1"));
        }
        Map<String, Object> cm = new LinkedHashMap<>();
        cm.put("apiVersion", "v1");
        cm.put("kind", "ConfigMap");
        cm.put("metadata", cmMeta);
        cm.put("data", new LinkedHashMap<>(bodiesByKey(bodies)));

        Map<String, Object> jobMeta = metadata("castle-register-" + service + "-" + hash, namespace, service);
        if (hook) {
            Map<String, Object> ann = new LinkedHashMap<>();
            ann.put("argocd.argoproj.io/hook", "Sync");
            ann.put("argocd.argoproj.io/hook-delete-policy", "BeforeHookCreation");
            jobMeta.put("annotations", ann);
        }
        List<Map<String, Object>> env = new ArrayList<>();
        env.add(m("name", "CASTLE_REGISTRY_URL", "value", url));
        if (authSecret != null) {
            env.add(secretEnv("CASTLE_REGISTRY_USER", authSecret, "username"));
            env.add(secretEnv("CASTLE_REGISTRY_PASSWORD", authSecret, "password"));
        }
        Map<String, Object> container = new LinkedHashMap<>();
        container.put("name", "register");
        container.put("image", image);
        container.put("command", List.of("/bin/sh", "-c", SCRIPT));
        container.put("env", env);
        container.put("volumeMounts", List.of(m("name", "schemas", "mountPath", "/schemas", "readOnly", true),
                m("name", "tmp", "mountPath", "/tmp")));
        container.put("resources", m("requests", m("cpu", "10m", "memory", "32Mi"),
                "limits", m("memory", "64Mi")));
        Map<String, Object> securityContext = new LinkedHashMap<>();
        securityContext.put("allowPrivilegeEscalation", false);
        securityContext.put("capabilities", m("drop", List.of("ALL")));
        securityContext.put("seccompProfile", m("type", "RuntimeDefault"));
        Object runAsUser = s.get("runAsUser");
        if (runAsUser != null) {
            // Plain Kubernetes with Pod Security "restricted": the default image runs as root, so name a user.
            // On OpenShift leave it out: the restricted SCC assigns a UID from the namespace range.
            if (!(runAsUser instanceof Number n) || n.longValue() <= 0) {
                throw new IllegalArgumentException("generators.registry.runAsUser must be a positive number");
            }
            securityContext.put("runAsNonRoot", true);
            securityContext.put("runAsUser", ((Number) runAsUser).longValue());
        }
        container.put("securityContext", securityContext);

        Map<String, Object> podSpec = new LinkedHashMap<>();
        podSpec.put("restartPolicy", "Never");
        podSpec.put("containers", List.of(container));
        podSpec.put("volumes", List.of(m("name", "schemas", "configMap", m("name", configMap)),
                m("name", "tmp", "emptyDir", m())));
        Map<String, Object> jobSpec = new LinkedHashMap<>();
        jobSpec.put("backoffLimit", 2);
        jobSpec.put("podFailurePolicy", m("rules", List.of(m("action", "FailJob",
                "onExitCodes", m("containerName", "register", "operator", "In", "values", List.of(3))))));
        jobSpec.put("template", m("spec", podSpec));
        Map<String, Object> job = new LinkedHashMap<>();
        job.put("apiVersion", "batch/v1");
        job.put("kind", "Job");
        job.put("metadata", jobMeta);
        job.put("spec", jobSpec);

        return List.of(new GeneratedFile("schemas/" + configMap + ".yaml", yaml(cm)),
                new GeneratedFile("schemas/castle-register-" + service + ".yaml", yaml(job)));
    }

    /** A schema and its registry type. */
    record Schema(String type, String text) {
    }

    private Optional<Schema> schemaOf(GenerationInput in, CastleModel.Message m) {
        String ref = m.schemaRef();
        if (ref != null && (ref.startsWith("http://") || ref.startsWith("https://"))) {
            return Optional.empty();
        }
        if (ref != null && !ref.startsWith("#")) {
            if (ref.contains("#")) {
                throw new IllegalArgumentException("Schema reference '" + ref + "' points into a file; "
                        + "reference a whole schema file so it can be registered");
            }
            if (in.modelDir() == null) {
                throw new IllegalArgumentException("Schema reference '" + ref + "' is relative, but the model's directory is unknown");
            }
            Path file = in.modelDir().resolve(ref).normalize();
            try {
                return Optional.of(new Schema(type(m.schemaFormat(), ref), Files.readString(file)));
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot read schema " + file + " for message '" + m.id() + "'", e);
            }
        }
        // Inline, or a local '#/...' reference: payload.schema under a schemaFormat, or the payload itself.
        Object payload = payloadOf(in, m);
        if (!(payload instanceof Map<?, ?> p)) {
            return Optional.empty();
        }
        Object schema = p.containsKey("schemaFormat") ? p.get("schema") : p;
        if (schema instanceof Map<?, ?> sm && sm.get("$ref") instanceof String local && local.startsWith("#")) {
            schema = in.document().at(local.substring(1));
        }
        if (!(schema instanceof Map<?, ?>)) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Schema(type(m.schemaFormat(), null), JSON.writeValueAsString(schema)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The message's payload, following a message given as {@code $ref: '#/components/messages/x'}. */
    private static Object payloadOf(GenerationInput in, CastleModel.Message m) {
        if (in.document() == null) {
            return null;
        }
        Object msg = in.document().at(m.pointer());
        if (msg instanceof Map<?, ?> mm && mm.get("$ref") instanceof String ref && ref.startsWith("#")) {
            msg = in.document().at(ref.substring(1));
        }
        return msg instanceof Map<?, ?> mm ? mm.get("payload") : null;
    }

    static String type(String schemaFormat, String ref) {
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

    private static String body(Schema schema) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("schemaType", schema.type());
        b.put("schema", schema.type().equals("PROTOBUF") ? schema.text() : compact(schema.text()));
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

    private static Map<String, String> bodiesByKey(Map<String, String> bodies) {
        Map<String, String> out = new TreeMap<>();
        bodies.forEach((subject, body) -> {
            if (!subject.matches("[-._a-zA-Z0-9]+")) {
                throw new IllegalArgumentException("Subject '" + subject + "' can't be a ConfigMap key");
            }
            out.put(subject + ".json", body);
        });
        return out;
    }

    private static Map<String, Object> secretEnv(String name, String secret, String key) {
        return m("name", name, "valueFrom", m("secretKeyRef", m("name", secret, "key", key)));
    }

    private static Map<String, Object> metadata(String name, String namespace, String service) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name);
        if (namespace != null) {
            m.put("namespace", namespace);
        }
        m.put("labels", m("app.kubernetes.io/managed-by", "castle", "castle.io/service", service));
        return m;
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String yaml(Map<String, Object> doc) {
        DumpSettings settings = DumpSettings.builder().setDefaultFlowStyle(FlowStyle.BLOCK).setIndent(2)
                .setIndicatorIndent(2).setIndentWithIndicator(true).setSplitLines(false)
                .setDefaultScalarStyle(ScalarStyle.PLAIN).build();
        return "# Generated by castle generate --target registry. Do not edit; change the model instead.\n"
                + new Dump(settings).dumpToString(doc);
    }

    /** An ordered map from key, value pairs, so the output is stable across runs. */
    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            out.put((String) kv[i], kv[i + 1]);
        }
        return out;
    }

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : v.toString();
    }
}
