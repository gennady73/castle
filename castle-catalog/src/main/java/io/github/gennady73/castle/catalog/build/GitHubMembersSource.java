package io.github.gennady73.castle.catalog.build;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Reads members of each team's GitHub team: {@code GET /orgs/:org/teams/:slug/members}. */
public final class GitHubMembersSource implements CatalogSource {

    private final String api;
    private final String org;
    private final String token;
    private final Http http = new Http();

    public GitHubMembersSource(String api, String org, String token) {
        this.api = (api == null ? "https://api.github.com" : api).replaceAll("/+$", "");
        this.org = org;
        this.token = token;
    }

    @Override
    public String name() {
        return "github:" + org;
    }

    @Override
    public void contribute(CatalogBuilder builder) throws IOException, InterruptedException {
        Map<String, String> headers = token == null ? Map.of("X-GitHub-Api-Version", "2022-11-28")
                : Map.of("Authorization", "Bearer " + token, "X-GitHub-Api-Version", "2022-11-28");
        for (CatalogBuilder.TeamDraft team : builder.teams()) {
            if (team.group() == null) {
                continue;
            }
            List<String> logins = new ArrayList<>();
            for (int page = 1; page <= 50; page++) {
                JsonNode arr = http.get(api + "/orgs/" + org + "/teams/" + team.group() + "/members?per_page=100&page=" + page,
                        headers);
                if (!arr.isArray() || arr.isEmpty()) {
                    break;
                }
                arr.forEach(m -> logins.add(m.path("login").asText()));
                if (arr.size() < 100) {
                    break;
                }
            }
            builder.addMembers(team.id(), logins);
        }
    }
}
