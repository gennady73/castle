package io.github.gennady73.castle.atlassian;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.gennady73.castle.issues.IssueTracker;
import java.util.List;

/**
 * Jira issues in one project as an {@link IssueTracker} (ADR 0016). Refs are issue keys such as
 * {@code KAAS-7}. Markdown bodies become ADF; {@code - [ ]} lines become action items people can
 * tick, or plain bullets on a site that refuses them. An issue counts as closed once its status is
 * in the workflow's Done category.
 */
public final class JiraIssues implements IssueTracker {

    private final JiraApi api;
    private final String project;
    private final String issueType;
    private boolean tasks = true;

    public JiraIssues(JiraApi api, String project, String issueType) {
        if (project == null || !project.matches("[A-Z][A-Z0-9_]+")) {
            throw new IllegalArgumentException("Jira project key must look like KAAS, got: " + project);
        }
        this.api = api;
        this.project = project;
        this.issueType = issueType == null ? "Task" : issueType;
    }

    @Override
    public List<Issue> issues(String label) throws Exception {
        String jql = "project = \"" + project + "\" AND labels = \"" + label.replace("\"", "") + "\" ORDER BY created ASC";
        return api.search(jql).stream().map(JiraIssues::issue).toList();
    }

    static Issue issue(JiraApi.Issue i) {
        return new Issue(i.key(), i.summary(), Adf.toText(i.description()), !i.done(), i.created(), i.resolved(), i.labels());
    }

    @Override
    public String create(String title, String markdown, List<String> labels) throws Exception {
        try {
            return api.create(project, issueType, title, Adf.fromMarkdown(markdown, tasks), labels);
        } catch (JiraApi.JiraException e) {
            if (e.status != 400 || !tasks || !markdown.contains("- [")) {
                throw e;
            }
            tasks = false; // this site refuses action items in descriptions; use plain bullets
            return api.create(project, issueType, title, Adf.fromMarkdown(markdown, false), labels);
        }
    }

    @Override
    public void updateDescription(Issue issue, String markdown) throws Exception {
        try {
            api.setDescription(issue.ref(), Adf.fromMarkdown(markdown, tasks));
        } catch (JiraApi.JiraException e) {
            if (e.status != 400 || !tasks || !markdown.contains("- [")) {
                throw e;
            }
            tasks = false;
            api.setDescription(issue.ref(), Adf.fromMarkdown(markdown, false));
        }
    }

    @Override
    public boolean sameDescription(Issue issue, String markdown) {
        return issue.description().equals(Adf.toText(Adf.fromMarkdown(markdown, tasks)));
    }

    @Override
    public void addLabels(Issue issue, List<String> labels) throws Exception {
        api.addLabels(issue.ref(), labels);
    }

    @Override
    public void comment(Issue issue, String markdown) throws Exception {
        JsonNode body = Adf.fromMarkdown(markdown, false);
        api.comment(issue.ref(), body);
    }
}
