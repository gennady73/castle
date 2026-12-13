package io.github.gennady73.castle.issues;

import java.time.Instant;
import java.util.List;

/**
 * Where Castle's periodic controls keep their issues: GitLab issues or Jira (ADR 0016). Castle
 * finds its own issues by label and by a marker line in the description, never by title, so
 * people can rename them. Bodies are Markdown; an implementation converts them as needed.
 */
public interface IssueTracker {

    /**
     * One issue.
     *
     * @param ref how people refer to it, such as {@code #12} or {@code KAAS-7}
     * @param description the body as plain text or Markdown, searched for markers
     * @param open false once the issue is closed or done
     */
    record Issue(String ref, String title, String description, boolean open, Instant createdAt, Instant closedAt,
            List<String> labels) {
        public Issue {
            labels = labels == null ? List.of() : List.copyOf(labels);
        }
    }

    /** Every issue with this label, open and closed. */
    List<Issue> issues(String label) throws Exception;

    /**
     * @return the new issue's {@link Issue#ref()}, or the ref of an open issue with the same marker that
     *     a run created moments ago (see {@link #existed})
     */
    String create(String title, String markdown, List<String> labels) throws Exception;

    /**
     * Whether {@link #create} returned an issue that already existed, because the tracker's search had
     * not caught up with a run moments ago. Trackers whose search is immediate never do that.
     */
    default boolean existed(String ref) {
        return false;
    }

    void updateDescription(Issue issue, String markdown) throws Exception;

    void addLabels(Issue issue, List<String> labels) throws Exception;

    void comment(Issue issue, String markdown) throws Exception;

    /**
     * Whether the issue's body already says {@code markdown}. Trackers that store another format
     * compare what they can. Line endings and trailing whitespace don't count: GitLab, for one,
     * drops the final newline, and comparing exactly would rewrite the issue on every run.
     */
    default boolean sameDescription(Issue issue, String markdown) {
        return issue.description() != null && normalized(issue.description()).equals(normalized(markdown));
    }

    private static String normalized(String text) {
        return text.replace("\r\n", "\n").stripTrailing();
    }
}
