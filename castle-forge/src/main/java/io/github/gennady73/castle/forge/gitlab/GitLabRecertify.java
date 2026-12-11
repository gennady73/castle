package io.github.gennady73.castle.forge.gitlab;

import io.github.gennady73.castle.recertify.Recertification;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Runs a recertification round on GitLab issues, one issue per owning team (ADR 0005 evidence:
 * the closed issue, its ticks and who closed it). Report only: an overdue issue gets a label and
 * one note, and nothing is revoked. Safe to run often: a team gets a new issue only when its
 * period has passed since the last one was closed.
 */
public final class GitLabRecertify {

    public static final String LABEL = "castle-recertify";
    public static final String OVERDUE = "castle-overdue";

    private final GitLabApi api;

    public GitLabRecertify(GitLabApi api) {
        this.api = api;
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
        List<GitLabApi.Issue> issues = api.issues(LABEL);
        List<Line> out = new ArrayList<>();
        for (Recertification.TeamReview r : reviews) {
            List<GitLabApi.Issue> mine = issues.stream().filter(i -> i.description().contains(r.marker())).toList();
            Duration period = Duration.ofDays(r.periodDays());
            Optional<GitLabApi.Issue> open = mine.stream().filter(i -> "opened".equals(i.state())).findFirst();
            if (open.isPresent()) {
                GitLabApi.Issue i = open.get();
                if (i.createdAt() != null && i.createdAt().plus(period).isBefore(now) && !i.labels().contains(OVERDUE)) {
                    if (!dryRun) {
                        api.addIssueLabels(i.iid(), List.of(OVERDUE));
                        api.createIssueNote(i.iid(), "Castle: this recertification is overdue: it has been open for more than "
                                + r.periodDays() + " days. Nothing is revoked automatically; the platform team follows up.");
                    }
                    out.add(new Line(r.team(), "overdue", i.iid()));
                } else {
                    out.add(new Line(r.team(), "waiting", i.iid()));
                }
                continue;
            }
            Optional<Instant> lastClosed = mine.stream().map(GitLabApi.Issue::closedAt).filter(t -> t != null)
                    .max(Comparator.naturalOrder());
            if (lastClosed.isPresent() && lastClosed.get().plus(period).isAfter(now)) {
                out.add(new Line(r.team(), "certified until " + lastClosed.get().plus(period), 0));
                continue;
            }
            long iid = dryRun ? 0 : api.createIssue(r.title(), Recertification.markdown(r),
                    r.team() == null ? List.of(LABEL) : List.of(LABEL, r.team()));
            out.add(new Line(r.team(), dryRun ? "would open" : "opened", iid));
        }
        return out;
    }
}
