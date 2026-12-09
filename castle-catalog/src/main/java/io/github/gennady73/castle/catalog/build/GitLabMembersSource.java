package io.github.gennady73.castle.catalog.build;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads members of each team's GitLab group, including inherited members, with
 * {@code GET /api/v4/groups/:id/members/all}. Works on GitLab CE (Free). Only active users count.
 */
public final class GitLabMembersSource implements CatalogSource {

    private final String baseUrl;
    private final String token;
    private final Http http = new Http();

    public GitLabMembersSource(String baseUrl, String token) {
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.token = token;
    }

    @Override
    public String name() {
        return "gitlab:" + baseUrl;
    }

    @Override
    public void contribute(CatalogBuilder builder) throws IOException, InterruptedException {
        Map<String, String> headers = token == null ? Map.of() : Map.of("PRIVATE-TOKEN", token);
        for (CatalogBuilder.TeamDraft team : builder.teams()) {
            if (team.group() == null) {
                continue;
            }
            String id = URLEncoder.encode(team.group(), StandardCharsets.UTF_8);
            List<String> logins = new ArrayList<>();
            for (int page = 1; page <= 50; page++) {
                JsonNode arr = http.get(baseUrl + "/api/v4/groups/" + id + "/members/all?per_page=100&page=" + page, headers);
                if (!arr.isArray() || arr.isEmpty()) {
                    break;
                }
                for (JsonNode m : arr) {
                    if (!m.has("state") || "active".equals(m.path("state").asText())) {
                        logins.add(m.path("username").asText());
                    }
                }
                if (arr.size() < 100) {
                    break;
                }
            }
            builder.addMembers(team.id(), logins);
        }
    }
}
