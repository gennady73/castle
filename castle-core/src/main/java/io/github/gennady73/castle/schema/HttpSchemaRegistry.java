package io.github.gennady73.castle.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * The Confluent-compatible API, which Confluent Schema Registry serves at its root and Apicurio
 * Registry under {@code /apis/ccompat/v7}. It only reads:
 * {@code POST /compatibility/subjects/<subject>/versions/latest?verbose=true} tests a schema and
 * stores nothing.
 *
 * <p>Apicurio before 3.4 (including Red Hat build 3.3) ignores {@code verbose} and answers only
 * {@code "is_compatible": false}. For an Apicurio URL Castle then asks Apicurio's own API for the
 * reasons with a dry run ({@code POST /apis/registry/v3/groups/default/artifacts/<subject>/versions?dryRun=true}),
 * which also stores nothing.
 */
public final class HttpSchemaRegistry implements SchemaRegistry {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** The default message when the registry says "incompatible" and nothing more. */
    static final String NO_REASON = "the registry reports the schema as incompatible";

    private static final java.util.regex.Pattern APICURIO_CCOMPAT =
            java.util.regex.Pattern.compile("^(.*)/apis/ccompat/v[0-9]+$");

    private final String url;
    private final String authorization;
    private final HttpClient client;

    /**
     * @param user and {@code password}: basic authentication, or null for none
     */
    public HttpSchemaRegistry(String url, String user, String password) {
        this.url = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        this.authorization = user == null || user.isEmpty() ? null
                : "Basic " + Base64.getEncoder().encodeToString((user + ":" + (password == null ? "" : password))
                        .getBytes(StandardCharsets.UTF_8));
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .proxy(java.net.ProxySelector.getDefault()).build();
    }

    @Override
    public String describe() {
        return url;
    }

    @Override
    public Answer test(Subjects.Subject subject) {
        String path = "/compatibility/subjects/" + URLEncoder.encode(subject.name(), StandardCharsets.UTF_8)
                .replace("+", "%20") + "/versions/latest?verbose=true";
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url + path))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/vnd.schemaregistry.v1+json")
                .header("Accept", "application/vnd.schemaregistry.v1+json, application/json")
                .POST(HttpRequest.BodyPublishers.ofString(subject.body()));
        if (authorization != null) {
            req.header("Authorization", authorization);
        }
        HttpResponse<String> res;
        try {
            res = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            return Answer.of(Result.UNAVAILABLE, "cannot reach " + url + ": " + reason(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Answer.of(Result.UNAVAILABLE, "interrupted");
        } catch (IllegalArgumentException e) {
            return Answer.of(Result.UNAVAILABLE, "bad registry URL '" + url + "': " + e.getMessage());
        }
        Answer answer = interpret(res.statusCode(), res.body());
        if (answer.result() == Result.INCOMPATIBLE && answer.messages().equals(List.of(NO_REASON))) {
            List<String> reasons = apicurioReasons(subject);
            if (!reasons.isEmpty()) {
                return new Answer(Result.INCOMPATIBLE, reasons);
            }
        }
        if (answer.result() == Result.COMPATIBLE && !hasVersions(subject.name())) {
            // Apicurio answers 200 "compatible" for a subject it doesn't have; Confluent answers 404.
            return Answer.of(Result.NEW_SUBJECT);
        }
        return answer;
    }

    /** Whether the subject has versions; true when unsure, so a compatible answer stands as is. */
    private boolean hasVersions(String subject) {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url + "/subjects/"
                        + URLEncoder.encode(subject, StandardCharsets.UTF_8).replace("+", "%20") + "/versions"))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/vnd.schemaregistry.v1+json, application/json")
                .GET();
        if (authorization != null) {
            req.header("Authorization", authorization);
        }
        try {
            HttpResponse<String> res = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
            return res.statusCode() != 404;
        } catch (IOException e) {
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return true;
        }
    }

    /**
     * Apicurio's reasons for refusing the schema, from a dry run on its own API; empty when the URL
     * is not Apicurio's ccompat API or the dry run gives none.
     */
    private List<String> apicurioReasons(Subjects.Subject subject) {
        java.util.regex.Matcher m = APICURIO_CCOMPAT.matcher(url);
        if (!m.matches()) {
            return List.of();
        }
        try {
            JsonNode request = JSON.readTree(subject.body());
            String schema = request.path("schema").asText(null);
            if (schema == null) {
                return List.of();
            }
            String type = request.path("schemaType").asText(subject.schemaType() == null ? "AVRO" : subject.schemaType());
            var content = JSON.createObjectNode();
            content.putObject("content").put("content", schema)
                    .put("contentType", "PROTOBUF".equalsIgnoreCase(type) ? "application/x-protobuf" : "application/json");
            String path = "/apis/registry/v3/groups/default/artifacts/"
                    + URLEncoder.encode(subject.name(), StandardCharsets.UTF_8).replace("+", "%20") + "/versions?dryRun=true";
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(m.group(1) + path))
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(content)));
            if (authorization != null) {
                req.header("Authorization", authorization);
            }
            HttpResponse<String> res = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
            // The API spec lists 409; 3.3.4 answers 400 with the causes (seen live on the sandbox).
            return res.statusCode() == 400 || res.statusCode() == 409 ? violations(res.body()) : List.of();
        } catch (IOException | IllegalArgumentException e) {
            return List.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        }
    }

    /** Apicurio's rule violation causes as "description at context". Package-private for tests. */
    static List<String> violations(String body) {
        List<String> out = new ArrayList<>();
        try {
            JSON.readTree(body).path("causes").forEach(c -> {
                String d = c.path("description").asText("");
                String ctx = c.path("context").asText("");
                if (!d.isEmpty()) {
                    out.add(ctx.isEmpty() ? d : d + " at " + ctx);
                }
            });
        } catch (IOException e) {
            return List.of();
        }
        return List.copyOf(out);
    }

    /** A readable reason: some connection errors carry no message, only their type. */
    static String reason(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.ConnectException && (t.getMessage() == null || t.getMessage().isBlank())) {
                return "connection refused";
            }
            if (t instanceof java.net.http.HttpTimeoutException) {
                return "timed out";
            }
        }
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && !t.getMessage().isBlank()) {
                return t.getMessage();
            }
        }
        return e.getClass().getSimpleName();
    }

    /** Maps the registry's answer. Package-private for tests. */
    static Answer interpret(int status, String body) {
        JsonNode node;
        try {
            node = body == null || body.isBlank() ? JSON.createObjectNode() : JSON.readTree(body);
        } catch (IOException e) {
            node = JSON.createObjectNode();
        }
        int errorCode = node.path("error_code").asInt(0);
        if (status == 200 && node.has("is_compatible")) {
            if (node.get("is_compatible").asBoolean()) {
                return Answer.of(Result.COMPATIBLE);
            }
            List<String> messages = new ArrayList<>();
            node.path("messages").forEach(m -> messages.add(m.asText()));
            if (messages.isEmpty()) {
                messages.add(NO_REASON);
            }
            return new Answer(Result.INCOMPATIBLE, List.copyOf(messages));
        }
        // 40401 subject not found, 40402 version not found: nothing to compare with yet.
        if (status == 404 && (errorCode == 40401 || errorCode == 40402)) {
            return Answer.of(Result.NEW_SUBJECT);
        }
        // 42201 / 422: the schema itself is invalid, which no registry will accept.
        if (status == 422 && errorCode != 0) {
            return new Answer(Result.INCOMPATIBLE, List.of("the registry rejects the schema: "
                    + node.path("message").asText(body)));
        }
        String message = node.path("message").asText("");
        return Answer.of(Result.UNAVAILABLE, "HTTP " + status + (message.isEmpty() ? "" : ": " + message));
    }
}
