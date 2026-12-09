package io.github.gennady73.castle.discover;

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
import java.util.List;
import java.util.Optional;

/**
 * What discovery needs from a schema registry. The HTTP implementation uses the
 * Confluent-compatible API, which Apicurio also serves under {@code /apis/ccompat/v7}.
 */
public interface RegistryView {

    /** All subject names. */
    List<String> subjects() throws Exception;

    /** The schema type of the latest version (AVRO, JSON or PROTOBUF), if the subject exists. */
    Optional<String> latestSchemaType(String subject) throws Exception;

    /** The URL a model can reference for the latest schema of a subject. */
    String latestSchemaUrl(String subject);

    /** A registry that knows no subjects, for clusters without one. */
    RegistryView NONE = new RegistryView() {
        @Override
        public List<String> subjects() {
            return List.of();
        }

        @Override
        public Optional<String> latestSchemaType(String subject) {
            return Optional.empty();
        }

        @Override
        public String latestSchemaUrl(String subject) {
            return "";
        }
    };

    static RegistryView http(String baseUrl) {
        return new Http(baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl);
    }

    /** Confluent-compatible REST client. */
    final class Http implements RegistryView {
        private static final ObjectMapper JSON = new ObjectMapper();
        private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        private final String base;

        Http(String base) {
            this.base = base;
        }

        @Override
        public List<String> subjects() throws IOException, InterruptedException {
            List<String> out = new ArrayList<>();
            get(base + "/subjects").forEach(n -> out.add(n.asText()));
            return out;
        }

        @Override
        public Optional<String> latestSchemaType(String subject) throws IOException, InterruptedException {
            JsonNode n = get(base + "/subjects/" + encode(subject) + "/versions/latest");
            // The Confluent API leaves schemaType out for Avro.
            return Optional.of(n.path("schemaType").asText("AVRO"));
        }

        @Override
        public String latestSchemaUrl(String subject) {
            return base + "/subjects/" + encode(subject) + "/versions/latest/schema";
        }

        private static String encode(String s) {
            return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
        }

        private JsonNode get(String url) throws IOException, InterruptedException {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                    .header("Accept", "application/vnd.schemaregistry.v1+json, application/json").GET().build();
            HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() / 100 != 2) {
                throw new IOException("GET " + url + " returned HTTP " + res.statusCode());
            }
            return JSON.readTree(res.body());
        }
    }
}
