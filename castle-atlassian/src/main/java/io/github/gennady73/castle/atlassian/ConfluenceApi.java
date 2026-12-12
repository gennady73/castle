package io.github.gennady73.castle.atlassian;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * The few Confluence Cloud REST calls the topology publisher needs: find a space and a page,
 * create or update a page in storage format, keep a content property on it, and upload an
 * attachment. Pages and properties use the v2 API; attachments still need v1, which is the only
 * one that accepts uploads. Authenticates with an Atlassian account email and API token (basic auth).
 */
public class ConfluenceApi {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** A page with what an update needs. */
    public record Page(String id, String title, int version) {
    }

    /** A content property: its id, value and version, for an update. */
    public record Property(String id, String value, int version) {
    }

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String base;
    private final String auth;

    /**
     * @param siteUrl the site root, such as {@code https://example.atlassian.net} (with or without {@code /wiki})
     * @param user    the Atlassian account email
     * @param token   an API token of that account
     */
    public ConfluenceApi(String siteUrl, String user, String token) {
        String s = siteUrl.endsWith("/") ? siteUrl.substring(0, siteUrl.length() - 1) : siteUrl;
        this.base = s.endsWith("/wiki") ? s : s + "/wiki";
        this.auth = "Basic " + Base64.getEncoder().encodeToString((user + ":" + token).getBytes(StandardCharsets.UTF_8));
    }

    /** The space's numeric id, which the v2 API needs instead of its key. */
    public String spaceId(String key) throws IOException, InterruptedException {
        JsonNode r = get("/api/v2/spaces?keys=" + enc(key)).path("results");
        if (!r.isArray() || r.isEmpty()) {
            throw new IOException("Confluence space " + key + " not found, or the token cannot see it");
        }
        return r.get(0).path("id").asText();
    }

    public Optional<Page> findPage(String spaceId, String title) throws IOException, InterruptedException {
        JsonNode r = get("/api/v2/pages?space-id=" + enc(spaceId) + "&title=" + enc(title) + "&status=current").path("results");
        if (!r.isArray() || r.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(page(r.get(0)));
    }

    public Page createPage(String spaceId, String parentId, String title, String storage)
            throws IOException, InterruptedException {
        ObjectNode b = JSON.createObjectNode().put("spaceId", spaceId).put("status", "current").put("title", title);
        if (parentId != null && !parentId.isBlank()) {
            b.put("parentId", parentId);
        }
        b.putObject("body").put("representation", "storage").put("value", storage);
        return page(send(json("/api/v2/pages").POST(ofJson(b))));
    }

    public Page updatePage(Page page, String storage, String message) throws IOException, InterruptedException {
        ObjectNode b = JSON.createObjectNode().put("id", page.id()).put("status", "current").put("title", page.title());
        b.putObject("body").put("representation", "storage").put("value", storage);
        b.putObject("version").put("number", page.version() + 1).put("message", message);
        return page(send(json("/api/v2/pages/" + page.id()).PUT(ofJson(b))));
    }

    public Optional<Property> property(String pageId, String key) throws IOException, InterruptedException {
        JsonNode r = get("/api/v2/pages/" + pageId + "/properties?key=" + enc(key)).path("results");
        if (!r.isArray() || r.isEmpty()) {
            return Optional.empty();
        }
        JsonNode p = r.get(0);
        return Optional.of(new Property(p.path("id").asText(), p.path("value").asText(""),
                p.path("version").path("number").asInt(1)));
    }

    /** Creates the property, or updates it when {@code existing} is given. Values are stored as JSON strings. */
    public void putProperty(String pageId, String key, String value, Optional<Property> existing)
            throws IOException, InterruptedException {
        ObjectNode b = JSON.createObjectNode().put("key", key).put("value", value);
        if (existing.isPresent()) {
            b.putObject("version").put("number", existing.get().version() + 1);
            send(json("/api/v2/pages/" + pageId + "/properties/" + existing.get().id()).PUT(ofJson(b)));
        } else {
            send(json("/api/v2/pages/" + pageId + "/properties").POST(ofJson(b)));
        }
    }

    /**
     * Uploads a file to the page, adding a new version if one with the same name is there
     * (v1 {@code PUT .../child/attachment} creates or updates).
     */
    public void putAttachment(String pageId, String fileName, String mediaType, byte[] data)
            throws IOException, InterruptedException {
        String boundary = "castle-" + UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String head = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + fileName.replace("\"", "") + "\"\r\nContent-Type: " + mediaType + "\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.write(("\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"minorEdit\"\r\n\r\ntrue\r\n--"
                + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        send(request("/rest/api/content/" + pageId + "/child/attachment")
                .header("X-Atlassian-Token", "no-check")
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())));
    }

    private static Page page(JsonNode n) {
        return new Page(n.path("id").asText(), n.path("title").asText(), n.path("version").path("number").asInt(1));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private static HttpRequest.BodyPublisher ofJson(JsonNode n) throws IOException {
        return HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(n));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(60))
                .header("Authorization", auth).header("Accept", "application/json");
    }

    private HttpRequest.Builder json(String path) {
        return request(path).header("Content-Type", "application/json");
    }

    private JsonNode get(String path) throws IOException, InterruptedException {
        return send(request(path).GET());
    }

    private JsonNode send(HttpRequest.Builder b) throws IOException, InterruptedException {
        HttpRequest req = b.build();
        HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() / 100 != 2) {
            String body = res.body() == null ? "" : res.body();
            throw new IOException("Confluence " + req.method() + " " + req.uri().getPath() + " returned "
                    + res.statusCode() + ": " + (body.length() > 300 ? body.substring(0, 300) + "..." : body));
        }
        String body = res.body();
        return body == null || body.isBlank() ? JSON.createObjectNode() : JSON.readTree(body);
    }
}
