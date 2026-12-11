package io.github.gennady73.castle.catalog.build;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads Strimzi {@code KafkaTopic} resources from the GitOps folder of many GitLab projects
 * through the API, so the catalog can be built in the platform project while each service
 * project carries its own generated resources (ADR 0013, ADR 0014). The projects are a list, or
 * every project of a group and its subgroups. Each is read on its default branch; a project
 * without the folder is skipped. Archived projects are left out.
 */
public final class GitLabStrimziTopicSource implements CatalogSource {

    private static final int MAX_PAGES = 50;

    private final String baseUrl;
    private final String token;
    private final String group;
    private final List<String> projects;
    private final String path;
    private final String ownerLabel;
    private final String classificationLabel;
    private final Http http = new Http();

    public GitLabStrimziTopicSource(String baseUrl, String token, String group, List<String> projects, String path,
            String ownerLabel, String classificationLabel) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.token = token;
        this.group = group;
        this.projects = List.copyOf(projects);
        this.path = path.replaceAll("^/+|/+$", "");
        this.ownerLabel = ownerLabel == null ? StrimziTopicSource.DEFAULT_OWNER_LABEL : ownerLabel;
        this.classificationLabel = classificationLabel == null
                ? StrimziTopicSource.DEFAULT_CLASSIFICATION_LABEL : classificationLabel;
    }

    @Override
    public String name() {
        return "strimzi-gitlab:" + baseUrl;
    }

    private Map<String, String> headers() {
        return token == null ? Map.of() : Map.of("PRIVATE-TOKEN", token);
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private String api(String rest) {
        return baseUrl + "/api/v4" + rest;
    }

    /** A project to read: its full path and the branch to read it on. */
    private record Project(String path, String branch) {
    }

    @Override
    public void contribute(CatalogBuilder builder) throws IOException, InterruptedException {
        for (Project p : projects()) {
            if (p.branch() == null) {
                builder.warn("GitLab project " + p.path() + " has no default branch; skipped");
                continue;
            }
            for (String file : yamlFiles(p)) {
                String text = http.text(api("/projects/" + enc(p.path()) + "/repository/files/" + enc(file)
                        + "/raw?ref=" + enc(p.branch())), headers());
                StrimziTopicSource.readTopics(text, p.path() + ":" + file, builder, ownerLabel, classificationLabel);
            }
        }
    }

    private List<Project> projects() throws IOException, InterruptedException {
        List<Project> out = new ArrayList<>();
        if (group != null) {
            for (int page = 1; page <= MAX_PAGES; page++) {
                JsonNode arr = http.get(api("/groups/" + enc(group) + "/projects?include_subgroups=true&archived=false"
                        + "&order_by=path&sort=asc&per_page=100&page=" + page), headers());
                for (JsonNode n : arr) {
                    out.add(project(n));
                }
                if (arr.size() < 100) {
                    break;
                }
            }
        }
        for (String id : projects) {
            out.add(project(http.get(api("/projects/" + enc(id)), headers())));
        }
        return out;
    }

    private static Project project(JsonNode n) {
        String branch = n.path("default_branch").asText(null);
        return new Project(n.path("path_with_namespace").asText(), branch == null || branch.isBlank() ? null : branch);
    }

    private List<String> yamlFiles(Project p) throws IOException, InterruptedException {
        List<String> files = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode arr;
            try {
                arr = http.get(api("/projects/" + enc(p.path()) + "/repository/tree?path=" + enc(path) + "&ref="
                        + enc(p.branch()) + "&recursive=true&per_page=100&page=" + page), headers());
            } catch (Http.NotFound e) {
                return List.of(); // no GitOps folder in this project
            }
            for (JsonNode n : arr) {
                String f = n.path("path").asText();
                if ("blob".equals(n.path("type").asText()) && (f.endsWith(".yaml") || f.endsWith(".yml"))) {
                    files.add(f);
                }
            }
            if (arr.size() < 100) {
                break;
            }
        }
        files.sort(String::compareTo);
        return files;
    }
}
