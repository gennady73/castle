package io.github.gennady73.castle.recertify;

import io.github.gennady73.castle.issues.IssueMarkers;
import io.github.gennady73.castle.issues.IssueTracker;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A round of the access-recertified control on any {@link IssueTracker}: one issue per owning team
 * (ADR 0005 evidence: the closed issue, its ticks and who closed it). Report only: an overdue issue
 * gets a label and one comment, and nothing is revoked. Safe to run often: a team gets a new issue
 * only when its period has passed since the last one was closed.
 */
public final class RecertifyRound {

    public static final String LABEL = "castle-recertify";
    public static final String OVERDUE = "castle-overdue";

    /** What happened to one team in this round. {@code ref} is null when no issue is involved. */
    public record Line(String team, String action, String ref) {
        @Override
        public String toString() {
            return (team == null ? "(no owner)" : team) + ": " + action + (ref != null ? " " + ref : "");
        }
    }

    private final IssueTracker tracker;

    public RecertifyRound(IssueTracker tracker) {
        this.tracker = tracker;
    }

    public List<Line> run(List<Recertification.TeamReview> reviews, Instant now, boolean dryRun) throws Exception {
        List<IssueTracker.Issue> issues = tracker.issues(LABEL);
        List<Line> out = new ArrayList<>();
        for (Recertification.TeamReview r : reviews) {
            String marker = IssueMarkers.inner(r.marker());
            List<IssueTracker.Issue> mine = issues.stream().filter(i -> IssueMarkers.contains(i.description(), marker)).toList();
            Duration period = Duration.ofDays(r.periodDays());
            Optional<IssueTracker.Issue> open = mine.stream().filter(IssueTracker.Issue::open).findFirst();
            if (open.isPresent()) {
                IssueTracker.Issue i = open.get();
                if (i.createdAt() != null && i.createdAt().plus(period).isBefore(now) && !i.labels().contains(OVERDUE)) {
                    if (!dryRun) {
                        tracker.addLabels(i, List.of(OVERDUE));
                        tracker.comment(i, "Castle: this recertification is overdue: it has been open for more than "
                                + r.periodDays() + " days. Nothing is revoked automatically; the platform team follows up.");
                    }
                    out.add(new Line(r.team(), "overdue", i.ref()));
                } else {
                    out.add(new Line(r.team(), "waiting", i.ref()));
                }
                continue;
            }
            Optional<Instant> lastClosed = mine.stream().map(IssueTracker.Issue::closedAt).filter(Objects::nonNull)
                    .max(Comparator.naturalOrder());
            if (lastClosed.isPresent() && lastClosed.get().plus(period).isAfter(now)) {
                out.add(new Line(r.team(), "certified until " + lastClosed.get().plus(period), null));
                continue;
            }
            String ref = dryRun ? null : tracker.create(r.title(), Recertification.markdown(r),
                    r.team() == null ? List.of(LABEL) : List.of(LABEL, r.team()));
            out.add(new Line(r.team(), dryRun ? "would open" : tracker.existed(ref) ? "waiting" : "opened", ref));
        }
        return out;
    }
}
