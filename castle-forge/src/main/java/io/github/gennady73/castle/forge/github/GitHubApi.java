package io.github.gennady73.castle.forge.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The few GitHub REST calls the adapter needs. Works with the workflow's {@code GITHUB_TOKEN}. */
public class GitHubApi {

    private static final ObjectMapper JSON = new ObjectMapper();

    public record PullRequest(long number, String author, String headSha) {
    }

    /** A submitted review. {@code commitId} is the commit the reviewer looked at. */
    public record Review(String login, String state, String commitId) {
    }

    public record Comment(long id, String body) {
    }

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String base;
    private final String repo;
    private final String token;

    /**
     * @param apiUrl the REST root, {@code https://api.github.com} or a GitHub Enterprise URL ({@code GITHUB_API_URL})
     * @param repo   {@code owner/name} ({@code GITHUB_REPOSITORY})
     * @param token  a token that can read pull requests and write issue comments
     */
    public GitHubApi(String apiUrl, String repo, String token) {
        this.base = apiUrl.endsWith("/") ? apiUrl.substring(0, apiUrl.length() - 1) : apiUrl;
        this.repo = repo;
        this.token = token;
    }

    private String r(String path) {
        return base + "/repos/" + repo + path;
    }

    public PullRequest pullRequest(long number) throws IOException, InterruptedException {
        JsonNode n = get(r("/pulls/" + number));
        return new PullRequest(n.path("number").asLong(), n.path("user").path("login").asText(null),
                n.path("head").path("sha").asText(null));
    }

    /** All reviews, oldest first, as GitHub returns them. */
    public List<Review> reviews(long number) throws IOException, InterruptedException {
        List<Review> out = new ArrayList<>();
        for (JsonNode n : getAll(r("/pulls/" + number + "/reviews"))) {
            out.add(new Review(n.path("user").path("login").asText(), n.path("state").asText(),
                    n.path("commit_id").asText(null)));
        }
        return out;
    }

    public List<Comment> comments(long number) throws IOException, InterruptedException {
        List<Comment> out = new ArrayList<>();
        for (JsonNode n : getAll(r("/issues/" + number + "/comments"))) {
            out.add(new Comment(n.path("id").asLong(), n.path("body").asText("")));
        }
        return out;
    }

    public void createComment(long number, String body) throws IOException, InterruptedException {
        send(r("/issues/" + number + "/comments"), "POST", body);
    }

    public void updateComment(long commentId, String body) throws IOException, InterruptedException {
        send(r("/issues/comments/" + commentId), "PATCH", body);
    }

    private JsonNode get(String url) throws IOException, InterruptedException {
        return JSON.readTree(send(url, "GET", null));
    }

    private List<JsonNode> getAll(String url) throws IOException, InterruptedException {
        List<JsonNode> out = new ArrayList<>();
        for (int page = 1; page <= 100; page++) {
            JsonNode n = get(url + (url.contains("?") ? "&" : "?") + "per_page=100&page=" + page);
            n.forEach(out::add);
            if (n.size() < 100) {
                break;
            }
        }
        return out;
    }

    private String send(String url, String method, String commentBody) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28");
        if (commentBody == null) {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            b.header("Content-Type", "application/json").method(method,
                    HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("body", commentBody))));
        }
        HttpRequest req = b.build();
        HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() / 100 != 2) {
            throw new IOException(method + " " + url + " returned HTTP " + res.statusCode()
                    + (res.statusCode() == 403 ? " (does the workflow grant pull-requests: write?)" : ""));
        }
        return res.body();
    }
}
