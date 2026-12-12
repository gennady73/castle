package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.forge.github.GitHubApi;
import io.github.gennady73.castle.forge.github.GitHubGate;
import io.github.gennady73.castle.forge.gitlab.GitLabApi;
import io.github.gennady73.castle.forge.gitlab.GitLabGate;
import io.github.gennady73.castle.topology.publish.TopologyPublisher;
import java.util.Map;
import java.util.function.Function;

/**
 * Posts the view as Castle's {@code topology} note on the merge request (GitLab) or comment on
 * the pull request (GitHub), and updates it on later runs. The forge comes from the CI
 * environment: GitLab when {@code CI_MERGE_REQUEST_IID} is set, GitHub when
 * {@code GITHUB_REPOSITORY} is. Tokens are the same variables as {@code castle gitlab note} and
 * {@code castle github note}: {@code CASTLE_GITLAB_TOKEN} and {@code GITHUB_TOKEN}, or the
 * variable named in {@code token-env}. {@code name} picks another note.
 */
public final class MergeRequestNotePublisher implements TopologyPublisher {

    /** Seam for tests. */
    static Function<String, String> env = System::getenv;
    /** Seam for tests: posts a note. */
    static Poster poster = MergeRequestNotePublisher::post;

    interface Poster {
        Result post(String forge, String name, String body, Map<String, String> settings) throws Exception;
    }

    @Override
    public String name() {
        return "mr-note";
    }

    @Override
    public Result publish(Publication p, Map<String, String> settings) throws Exception {
        String forge = settings.getOrDefault("forge", has("CI_MERGE_REQUEST_IID") ? "gitlab"
                : has("GITHUB_REPOSITORY") ? "github" : null);
        if (forge == null) {
            return new Result(null, false, "skipped mr-note: not running for a merge request");
        }
        String name = settings.getOrDefault("name", "topology");
        String body = "#### " + p.title() + "\n\n" + TopologyCommand.fence(p.format(), p.text());
        return poster.post(forge, name, body, settings);
    }

    private static Result result(String where, String name, boolean changed) {
        return new Result(where, changed, (changed ? "updated the " : "unchanged: the ") + name + " note on " + where);
    }

    private static boolean has(String var) {
        String v = env.apply(var);
        return v != null && !v.isBlank();
    }

    private static String need(String var) {
        String v = env.apply(var);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("mr-note needs $" + var);
        }
        return v;
    }

    private static Result post(String forge, String name, String body, Map<String, String> settings) throws Exception {
        switch (forge) {
            case "gitlab" -> {
                String token = need(settings.getOrDefault("token-env", "CASTLE_GITLAB_TOKEN"));
                long iid = Long.parseLong(need("CI_MERGE_REQUEST_IID"));
                String project = need("CI_PROJECT_ID");
                boolean changed = new GitLabGate(new GitLabApi(need("CI_API_V4_URL"), project, token))
                        .upsertNote(iid, name, body);
                return result("merge request !" + iid, name, changed);
            }
            case "github" -> {
                String token = need(settings.getOrDefault("token-env", "GITHUB_TOKEN"));
                String pr = settings.get("pr");
                if (pr == null) {
                    pr = GitHubCommand.prFromEvent(need("GITHUB_EVENT_PATH"));
                }
                String api = has("GITHUB_API_URL") ? env.apply("GITHUB_API_URL") : "https://api.github.com";
                boolean changed = new GitHubGate(new GitHubApi(api, need("GITHUB_REPOSITORY"), token))
                        .upsertComment(Long.parseLong(pr), name, body);
                return result("pull request #" + pr, name, changed);
            }
            default -> throw new IllegalArgumentException("mr-note forge must be gitlab or github, not " + forge);
        }
    }
}
