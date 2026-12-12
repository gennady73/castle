package io.github.gennady73.castle.forge.gitlab;

import io.github.gennady73.castle.recertify.Recertification;
import io.github.gennady73.castle.recertify.RecertifyRound;
import java.io.IOException;
import java.time.Instant;
import java.util.List;

/**
 * Runs a recertification round on GitLab issues: {@link RecertifyRound} over {@link GitLabIssues}.
 */
public final class GitLabRecertify {

    public static final String LABEL = RecertifyRound.LABEL;
    public static final String OVERDUE = RecertifyRound.OVERDUE;

    private final RecertifyRound round;

    public GitLabRecertify(GitLabApi api) {
        this.round = new RecertifyRound(new GitLabIssues(api));
    }

    /** What happened to one team in this round. */
    public record Line(String team, String action, long iid) {
        @Override
        public String toString() {
            return (team == null ? "(no owner)" : team) + ": " + action + (iid > 0 ? " #" + iid : "");
        }
    }

    public List<Line> run(List<Recertification.TeamReview> reviews, Instant now, boolean dryRun)
            throws IOException, InterruptedException {
        try {
            return round.run(reviews, now, dryRun).stream()
                    .map(l -> new Line(l.team(), l.action(), l.ref() == null ? 0 : Long.parseLong(l.ref().substring(1))))
                    .toList();
        } catch (IOException | InterruptedException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(e);
        }
    }
}
