package io.github.gennady73.castle.forge.gitlab;

import io.github.gennady73.castle.issues.IssueTracker;
import java.util.List;

/** GitLab project issues as an {@link IssueTracker}. Refs are {@code #iid}. */
public final class GitLabIssues implements IssueTracker {

    private final GitLabApi api;

    public GitLabIssues(GitLabApi api) {
        this.api = api;
    }

    static long iid(Issue i) {
        return Long.parseLong(i.ref().substring(1));
    }

    @Override
    public List<Issue> issues(String label) throws Exception {
        return api.issues(label).stream().map(i -> new Issue("#" + i.iid(), i.title(), i.description(),
                "opened".equals(i.state()), i.createdAt(), i.closedAt(), i.labels())).toList();
    }

    @Override
    public String create(String title, String markdown, List<String> labels) throws Exception {
        return "#" + api.createIssue(title, markdown, labels);
    }

    @Override
    public void updateDescription(Issue issue, String markdown) throws Exception {
        api.updateIssueDescription(iid(issue), markdown);
    }

    @Override
    public void addLabels(Issue issue, List<String> labels) throws Exception {
        api.addIssueLabels(iid(issue), labels);
    }

    @Override
    public void comment(Issue issue, String markdown) throws Exception {
        api.createIssueNote(iid(issue), markdown);
    }
}
