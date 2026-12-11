package io.github.gennady73.castle.forge.gitlab;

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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The few GitLab REST v4 calls the adapter needs. All of them work on GitLab Free.
 * Authenticates with a project or personal access token ({@code PRIVATE-TOKEN}).
 */
public class GitLabApi {

    private static final ObjectMapper JSON = new ObjectMapper();

    public record MergeRequest(long iid, String author, String sha, String title) {
    }

    public record Approval(String username, Instant approvedAt) {
    }

    public record Pipeline(long id, String sha, String status) {
    }

    public record Job(long id, String name, String status) {
    }

    public record Note(long id, String body) {
    }

    /** A file in the repository: its text and the last commit that changed it. */
    public record RepoFile(String content, String lastCommitId) {
    }

    /** An issue, with what the recertification round needs. */
    public record Issue(long iid, String title, String description, String state, Instant createdAt, Instant closedAt,
            List<String> labels) {
    }

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String base;
    private final String project;
    private final String token;

    /**
     * @param apiUrl  the v4 API root, such as {@code https://gitlab.example/api/v4} ({@code CI_API_V4_URL})
     * @param project the project id or full path ({@code CI_PROJECT_ID})
     * @param token   an access token with the {@code api} scope
     */
    public GitLabApi(String apiUrl, String project, String token) {
        this.base = apiUrl.endsWith("/") ? apiUrl.substring(0, apiUrl.length() - 1) : apiUrl;
        this.project = URLEncoder.encode(project, StandardCharsets.UTF_8);
        this.token = token;
    }

    private String p(String path) {
        return base + "/projects/" + project + path;
    }

    public MergeRequest mergeRequest(long iid) throws IOException, InterruptedException {
        return toMergeRequest(get(p("/merge_requests/" + iid)));
    }

    public List<MergeRequest> openMergeRequests() throws IOException, InterruptedException {
        List<MergeRequest> out = new ArrayList<>();
        for (JsonNode n : getAll(p("/merge_requests?state=opened"))) {
            out.add(toMergeRequest(n));
        }
        return out;
    }

    private static MergeRequest toMergeRequest(JsonNode n) {
        return new MergeRequest(n.path("iid").asLong(), n.path("author").path("username").asText(null),
                n.path("sha").asText(null), n.path("title").asText(""));
    }

    public List<Approval> approvals(long iid) throws IOException, InterruptedException {
        List<Approval> out = new ArrayList<>();
        for (JsonNode a : get(p("/merge_requests/" + iid + "/approvals")).path("approved_by")) {
            String at = a.path("approved_at").asText(null);
            out.add(new Approval(a.path("user").path("username").asText(), at == null ? null : Instant.parse(at)));
        }
        return out;
    }

    /**
     * The commit's own date. Whoever makes a commit can set it, so it is never trusted alone:
     * see {@link #pushedAt}.
     */
    public Instant commitDate(String sha) throws IOException, InterruptedException {
        return Instant.parse(get(p("/repository/commits/" + sha)).path("committed_date").asText());
    }

    /**
     * When GitLab recorded {@code sha} as the merge request's head: the {@code created_at} of the
     * merge request diff version for that commit. Set by GitLab on push, so a backdated commit
     * cannot move it. Empty if GitLab has not recorded that commit yet, which happens for a few
     * seconds after a push.
     */
    public Optional<Instant> pushedAt(long iid, String sha) throws IOException, InterruptedException {
        for (JsonNode v : get(p("/merge_requests/" + iid + "/versions"))) {
            if (sha != null && sha.equals(v.path("head_commit_sha").asText(null))) {
                String at = v.path("created_at").asText(null);
                return at == null ? Optional.empty() : Optional.of(Instant.parse(at));
            }
        }
        return Optional.empty();
    }

    /** The newest pipeline of a merge request, if any. */
    public Optional<Pipeline> latestPipeline(long iid) throws IOException, InterruptedException {
        JsonNode list = get(p("/merge_requests/" + iid + "/pipelines?per_page=1"));
        if (!list.isArray() || list.isEmpty()) {
            return Optional.empty();
        }
        JsonNode n = list.get(0);
        return Optional.of(new Pipeline(n.path("id").asLong(), n.path("sha").asText(null), n.path("status").asText()));
    }

    /** The latest attempt of every job in a pipeline. */
    public List<Job> jobs(long pipelineId) throws IOException, InterruptedException {
        List<Job> out = new ArrayList<>();
        for (JsonNode n : getAll(p("/pipelines/" + pipelineId + "/jobs"))) {
            out.add(new Job(n.path("id").asLong(), n.path("name").asText(), n.path("status").asText()));
        }
        return out;
    }

    public String artifact(long jobId, String path) throws IOException, InterruptedException {
        return send(HttpRequest.newBuilder(URI.create(p("/jobs/" + jobId + "/artifacts/" + path))).GET());
    }

    public void retryJob(long jobId) throws IOException, InterruptedException {
        send(HttpRequest.newBuilder(URI.create(p("/jobs/" + jobId + "/retry"))).POST(HttpRequest.BodyPublishers.noBody()));
    }

    public List<Note> notes(long iid) throws IOException, InterruptedException {
        List<Note> out = new ArrayList<>();
        for (JsonNode n : getAll(p("/merge_requests/" + iid + "/notes?sort=asc&order_by=created_at"))) {
            out.add(new Note(n.path("id").asLong(), n.path("body").asText("")));
        }
        return out;
    }

    public void createNote(long iid, String body) throws IOException, InterruptedException {
        send(jsonRequest(p("/merge_requests/" + iid + "/notes")).method("POST", body(body)));
    }

    public void updateNote(long iid, long noteId, String body) throws IOException, InterruptedException {
        send(jsonRequest(p("/merge_requests/" + iid + "/notes/" + noteId)).method("PUT", body(body)));
    }

    /** The file at {@code path} on {@code branch}, or empty when it doesn't exist there. */
    public Optional<RepoFile> file(String branch, String path) throws IOException, InterruptedException {
        HttpResponse<String> res = exchange(HttpRequest.newBuilder(URI.create(p("/repository/files/"
                + URLEncoder.encode(path, StandardCharsets.UTF_8) + "?ref=" + URLEncoder.encode(branch, StandardCharsets.UTF_8)))).GET());
        if (res.statusCode() == 404) {
            return Optional.empty();
        }
        check(res);
        JsonNode n = JSON.readTree(res.body());
        String content = new String(java.util.Base64.getMimeDecoder().decode(n.path("content").asText("")),
                StandardCharsets.UTF_8);
        return Optional.of(new RepoFile(content, n.path("last_commit_id").asText(null)));
    }

    /**
     * Commits one file to {@code branch}. With {@code previous}, the commit is refused when the
     * file changed since it was read, so a concurrent edit is never overwritten.
     *
     * @return the new commit's id
     */
    public String commitFile(String branch, String path, String content, String message, RepoFile previous)
            throws IOException, InterruptedException {
        Map<String, Object> action = new java.util.LinkedHashMap<>();
        action.put("action", previous == null ? "create" : "update");
        action.put("file_path", path);
        action.put("content", content);
        if (previous != null && previous.lastCommitId() != null) {
            action.put("last_commit_id", previous.lastCommitId());
        }
        String json = JSON.writeValueAsString(Map.of("branch", branch, "commit_message", message,
                "actions", List.of(action)));
        String res = send(jsonRequest(p("/repository/commits")).method("POST", HttpRequest.BodyPublishers.ofString(json)));
        return JSON.readTree(res).path("id").asText();
    }

    /** Every issue with this label, open and closed. */
    public List<Issue> issues(String label) throws IOException, InterruptedException {
        List<Issue> out = new ArrayList<>();
        for (JsonNode n : getAll(p("/issues?state=all&labels=" + URLEncoder.encode(label, StandardCharsets.UTF_8)))) {
            List<String> labels = new ArrayList<>();
            n.path("labels").forEach(l -> labels.add(l.asText()));
            out.add(new Issue(n.path("iid").asLong(), n.path("title").asText(""), n.path("description").asText(""),
                    n.path("state").asText(""), instant(n.path("created_at")), instant(n.path("closed_at")), labels));
        }
        return out;
    }

    private static Instant instant(JsonNode n) {
        return n.isMissingNode() || n.isNull() || n.asText().isBlank() ? null : Instant.parse(n.asText());
    }

    /** @return the new issue's iid */
    public long createIssue(String title, String description, List<String> labels) throws IOException, InterruptedException {
        String json = JSON.writeValueAsString(Map.of("title", title, "description", description,
                "labels", String.join(",", labels)));
        return JSON.readTree(send(jsonRequest(p("/issues")).method("POST", HttpRequest.BodyPublishers.ofString(json))))
                .path("iid").asLong();
    }

    public void updateIssueDescription(long iid, String description) throws IOException, InterruptedException {
        String json = JSON.writeValueAsString(Map.of("description", description));
        send(jsonRequest(p("/issues/" + iid)).method("PUT", HttpRequest.BodyPublishers.ofString(json)));
    }

    public void addIssueLabels(long iid, List<String> labels) throws IOException, InterruptedException {
        String json = JSON.writeValueAsString(Map.of("add_labels", String.join(",", labels)));
        send(jsonRequest(p("/issues/" + iid)).method("PUT", HttpRequest.BodyPublishers.ofString(json)));
    }

    public void createIssueNote(long iid, String body) throws IOException, InterruptedException {
        send(jsonRequest(p("/issues/" + iid + "/notes")).method("POST", body(body)));
    }

    private static HttpRequest.BodyPublisher body(String body) throws IOException {
        return HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("body", body)));
    }

    private static HttpRequest.Builder jsonRequest(String url) {
        return HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json");
    }

    private JsonNode get(String url) throws IOException, InterruptedException {
        return JSON.readTree(send(HttpRequest.newBuilder(URI.create(url)).GET()));
    }

    /** Follows GitLab's page parameter until a short page. */
    private List<JsonNode> getAll(String url) throws IOException, InterruptedException {
        List<JsonNode> out = new ArrayList<>();
        String sep = url.contains("?") ? "&" : "?";
        for (int page = 1; page <= 100; page++) {
            JsonNode n = get(url + sep + "per_page=100&page=" + page);
            n.forEach(out::add);
            if (n.size() < 100) {
                break;
            }
        }
        return out;
    }

    private String send(HttpRequest.Builder req) throws IOException, InterruptedException {
        HttpResponse<String> res = exchange(req);
        check(res);
        return res.body();
    }

    private HttpResponse<String> exchange(HttpRequest.Builder req) throws IOException, InterruptedException {
        HttpRequest r = req.timeout(Duration.ofSeconds(30)).header("PRIVATE-TOKEN", token)
                .header("Accept", "application/json").build();
        return client.send(r, HttpResponse.BodyHandlers.ofString());
    }

    private static void check(HttpResponse<String> res) throws IOException {
        if (res.statusCode() / 100 != 2) {
            throw new IOException(res.request().method() + " " + res.request().uri() + " returned HTTP " + res.statusCode());
        }
    }
}
