package io.github.gennady73.castle.forge.github;

import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.approval.Approvals;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.policy.Verdict;
import io.github.gennady73.castle.trial.Evidence;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The approval gate for GitHub. Reviews trigger the workflow again, and a required status check
 * blocks the merge, so no sweep is needed. Castle still decides with its own rules: the
 * requester never counts, and only a reviewer's latest decision on the head commit counts.
 */
public final class GitHubGate {

    /** Marker that lets Castle find and update its own comment. */
    public static String marker(String name) {
        return "<!-- castle:" + name + " -->";
    }

    /** Approvals read from the pull request, and reviewers whose approval is for an older commit. */
    public record Read(Approvals approvals, List<String> stale) {
    }

    private final GitHubApi api;

    public GitHubGate(GitHubApi api) {
        this.api = api;
    }

    public Read read(long number, Verdict verdict) throws IOException, InterruptedException {
        GitHubApi.PullRequest pr = api.pullRequest(number);
        // A reviewer's latest decision wins; comments do not change it.
        Map<String, GitHubApi.Review> latest = new LinkedHashMap<>();
        for (GitHubApi.Review r : api.reviews(number)) {
            if (r.state().equals("APPROVED") || r.state().equals("CHANGES_REQUESTED") || r.state().equals("DISMISSED")) {
                latest.put(r.login(), r);
            }
        }
        List<String> current = new ArrayList<>();
        List<String> stale = new ArrayList<>();
        latest.forEach((login, r) -> {
            if (!r.state().equals("APPROVED")) {
                return;
            }
            if (pr.headSha() != null && !pr.headSha().equals(r.commitId())) {
                stale.add(login);
            } else {
                current.add(login);
            }
        });
        return new Read(new Approvals(pr.author(), verdict.modelHash(), current), stale);
    }

    public ApprovalResult evaluate(long number, Verdict verdict, Catalog catalog) throws IOException, InterruptedException {
        return evaluate(number, verdict, catalog, null);
    }

    /** @param evidence trial evidence of this pipeline, or null when there is none */
    public ApprovalResult evaluate(long number, Verdict verdict, Catalog catalog, Evidence evidence)
            throws IOException, InterruptedException {
        Read r = read(number, verdict);
        ApprovalResult result = new Castle().approvals(verdict, r.approvals(), catalog, evidence);
        if (r.stale().isEmpty()) {
            return result;
        }
        List<String> messages = new ArrayList<>(result.messages());
        messages.add("Ignored approvals of an earlier commit: " + String.join(", ", r.stale()) + ". Approve again.");
        return new ApprovalResult(result.outcome(), result.modelHash(), result.items(), messages);
    }

    /** Adds Castle's comment, or replaces the one it posted before. Returns false when it was already up to date. */
    public boolean upsertComment(long number, String name, String body) throws IOException, InterruptedException {
        String marked = marker(name) + "\n" + body;
        for (GitHubApi.Comment c : api.comments(number)) {
            if (c.body().startsWith(marker(name))) {
                if (!c.body().equals(marked)) {
                    api.updateComment(c.id(), marked);
                    return true;
                }
                return false;
            }
        }
        api.createComment(number, marked);
        return true;
    }
}
