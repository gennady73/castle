package io.github.gennady73.castle.atlassian;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * The few Jira Cloud REST v3 calls Castle needs: search with JQL, create and edit issues, comment,
 * add labels, and move an issue through its workflow. Authenticates with an Atlassian account
 * email and API token (basic auth).
 */
public class JiraApi {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter JIRA_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ");
    static final String FIELDS = "summary,description,status,created,resolutiondate,statuscategorychangedate,labels";

    /** An issue with what Castle reads. {@code done} is true in the workflow's Done category. */
    public record Issue(String key, String summary, JsonNode description, String status, boolean done, Instant created,
            Instant resolved, List<String> labels) {
    }

    /** A comment on an issue. */
    public record Comment(String id, JsonNode body) {
    }

    /** A transition the workflow offers from the issue's current status. */
    public record Transition(String id, String name, String to) {
    }

    /** Jira refused a request; {@code status} is the HTTP status. */
    public static final class JiraException extends IOException {
        public final int status;

        JiraException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String base;
    private final String auth;

    /**
     * @param siteUrl the site root, such as {@code https://example.atlassian.net}
     * @param user    the Atlassian account email
     * @param token   an API token of that account
     */
    public JiraApi(String siteUrl, String user, String token) {
        String s = siteUrl.endsWith("/") ? siteUrl.substring(0, siteUrl.length() - 1) : siteUrl;
        for (String suffix : List.of("/jira", "/wiki")) {
            if (s.endsWith(suffix)) {
                s = s.substring(0, s.length() - suffix.length());
            }
        }
        this.base = s;
        this.auth = "Basic " + Base64.getEncoder().encodeToString((user + ":" + token).getBytes(StandardCharsets.UTF_8));
    }

    public String browseUrl(String key) {
        return base + "/browse/" + key;
    }

    /** Every issue that matches, following pages. */
    public List<Issue> search(String jql) throws IOException, InterruptedException {
        List<Issue> out = new ArrayList<>();
        String next = null;
        do {
            String q = "/rest/api/3/search/jql?jql=" + enc(jql) + "&fields=" + FIELDS + "&maxResults=100"
                    + (next == null ? "" : "&nextPageToken=" + enc(next));
            JsonNode r = send(request(q).GET());
            for (JsonNode n : r.path("issues")) {
                out.add(issue(n));
            }
            next = r.path("isLast").asBoolean(true) ? null : r.path("nextPageToken").asText(null);
        } while (next != null);
        return out;
    }

    public Issue get(String key) throws IOException, InterruptedException {
        return issue(send(request("/rest/api/3/issue/" + enc(key) + "?fields=" + FIELDS).GET()));
    }

    /** @return the new issue's key */
    public String create(String project, String issueType, String summary, JsonNode description, List<String> labels)
            throws IOException, InterruptedException {
        ObjectNode b = JSON.createObjectNode();
        ObjectNode f = b.putObject("fields");
        f.putObject("project").put("key", project);
        f.putObject("issuetype").put("name", issueType);
        f.put("summary", summary);
        f.set("description", description);
        labels.forEach(f.withArray("labels")::add);
        return send(json("/rest/api/3/issue").POST(ofJson(b))).path("key").asText();
    }

    public void setDescription(String key, JsonNode description) throws IOException, InterruptedException {
        ObjectNode b = JSON.createObjectNode();
        b.putObject("fields").set("description", description);
        send(json("/rest/api/3/issue/" + enc(key)).PUT(ofJson(b)));
    }

    public void addLabels(String key, List<String> labels) throws IOException, InterruptedException {
        ObjectNode b = JSON.createObjectNode();
        var ops = b.putObject("update").putArray("labels");
        labels.forEach(l -> ops.addObject().put("add", l));
        send(json("/rest/api/3/issue/" + enc(key)).PUT(ofJson(b)));
    }

    public void comment(String key, JsonNode body) throws IOException, InterruptedException {
        ObjectNode b = JSON.createObjectNode();
        b.set("body", body);
        send(json("/rest/api/3/issue/" + enc(key) + "/comment").POST(ofJson(b)));
    }

    /** The issue's comments, oldest first (first 100). */
    public List<Comment> comments(String key) throws IOException, InterruptedException {
        List<Comment> out = new ArrayList<>();
        for (JsonNode c : send(request("/rest/api/3/issue/" + enc(key) + "/comment?maxResults=100&orderBy=created").GET())
                .path("comments")) {
            out.add(new Comment(c.path("id").asText(), c.path("body")));
        }
        return out;
    }

    public void updateComment(String key, String commentId, JsonNode body) throws IOException, InterruptedException {
        ObjectNode b = JSON.createObjectNode();
        b.set("body", body);
        send(json("/rest/api/3/issue/" + enc(key) + "/comment/" + enc(commentId)).PUT(ofJson(b)));
    }

    public List<Transition> transitions(String key) throws IOException, InterruptedException {
        List<Transition> out = new ArrayList<>();
        for (JsonNode t : send(request("/rest/api/3/issue/" + enc(key) + "/transitions").GET()).path("transitions")) {
            out.add(new Transition(t.path("id").asText(), t.path("name").asText(), t.path("to").path("name").asText()));
        }
        return out;
    }

    public void transition(String key, String transitionId) throws IOException, InterruptedException {
        ObjectNode b = JSON.createObjectNode();
        b.putObject("transition").put("id", transitionId);
        send(json("/rest/api/3/issue/" + enc(key) + "/transitions").POST(ofJson(b)));
    }

    private static Issue issue(JsonNode n) {
        JsonNode f = n.path("fields");
        List<String> labels = new ArrayList<>();
        f.path("labels").forEach(l -> labels.add(l.asText()));
        boolean done = "done".equals(f.path("status").path("statusCategory").path("key").asText());
        Instant resolved = time(f.path("resolutiondate"));
        if (resolved == null && done) {
            resolved = time(f.path("statuscategorychangedate"));
        }
        return new Issue(n.path("key").asText(), f.path("summary").asText(""), f.path("description"),
                f.path("status").path("name").asText(""), done, time(f.path("created")), resolved, labels);
    }

    static Instant time(JsonNode n) {
        if (n == null || n.isNull() || n.isMissingNode() || n.asText().isBlank()) {
            return null;
        }
        String s = n.asText();
        try {
            return OffsetDateTime.parse(s, JIRA_TIME).toInstant();
        } catch (RuntimeException e) {
            return OffsetDateTime.parse(s).toInstant();
        }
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

    private JsonNode send(HttpRequest.Builder b) throws IOException, InterruptedException {
        HttpRequest req = b.build();
        HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() / 100 != 2) {
            String body = res.body() == null ? "" : res.body();
            throw new JiraException(res.statusCode(), "Jira " + req.method() + " " + req.uri().getPath() + " returned "
                    + res.statusCode() + ": " + (body.length() > 300 ? body.substring(0, 300) + "..." : body));
        }
        String body = res.body();
        return body == null || body.isBlank() ? JSON.createObjectNode() : JSON.readTree(body);
    }
}
