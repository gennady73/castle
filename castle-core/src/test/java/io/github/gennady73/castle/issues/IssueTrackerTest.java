package io.github.gennady73.castle.issues;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class IssueTrackerTest {

    private static final IssueTracker TRACKER = new IssueTracker() {
        @Override
        public List<Issue> issues(String label) {
            return List.of();
        }

        @Override
        public String create(String title, String markdown, List<String> labels) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void updateDescription(Issue issue, String markdown) {
        }

        @Override
        public void addLabels(Issue issue, List<String> labels) {
        }

        @Override
        public void comment(Issue issue, String markdown) {
        }
    };

    private static IssueTracker.Issue issue(String description) {
        return new IssueTracker.Issue("#1", "t", description, true, Instant.EPOCH, null, List.of());
    }

    @Test
    void ignoresTheFinalNewlineGitLabDrops() {
        assertTrue(TRACKER.sameDescription(issue("# Drift\n\n- a"), "# Drift\n\n- a\n"));
        assertTrue(TRACKER.sameDescription(issue("# Drift\r\n\r\n- a"), "# Drift\n\n- a\n"));
    }

    @Test
    void stillSeesARealChange() {
        assertFalse(TRACKER.sameDescription(issue("# Drift\n\n- a"), "# Drift\n\n- b\n"));
        assertFalse(TRACKER.sameDescription(issue(null), "x"));
    }
}
