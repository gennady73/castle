package io.github.gennady73.castle.issues;

import java.util.List;
import java.util.Optional;

/**
 * Keeps one open issue per report, such as a {@code castle scan} report. The report's first line
 * is its marker and finds the open issue to update; otherwise a new issue is opened. A report with
 * nothing to fix updates an open issue but opens none.
 */
public final class ReportIssue {

    private ReportIssue() {
    }

    /** @return a line for the job log */
    public static String upsert(IssueTracker tracker, String body, String title, String label, String cleanIf)
            throws Exception {
        String marker = IssueMarkers.of(body);
        Optional<IssueTracker.Issue> open = tracker.issues(label).stream()
                .filter(i -> i.open() && IssueMarkers.contains(i.description(), marker)).findFirst();
        boolean clean = cleanIf != null && body.contains(cleanIf);
        if (open.isPresent()) {
            if (tracker.sameDescription(open.get(), body)) {
                return "unchanged " + open.get().ref();
            }
            tracker.updateDescription(open.get(), body);
            return "updated " + open.get().ref();
        }
        if (clean) {
            return "nothing to report";
        }
        String ref = tracker.create(title, body, List.of(label));
        return (tracker.existed(ref) ? "found " : "opened ") + ref;
    }
}
