package io.github.gennady73.castle.atlassian;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.gennady73.castle.issues.IssueMarkers;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Mirrors a merge request on the developer's Jira request (ADR 0016): the issue whose key appears
 * in the merge request's title or branch gets one Castle comment, kept up to date, and moves
 * through the workflow with the merge request. The merge request still decides; Jira only shows it.
 *
 * <p>Castle's stages map to the site's own status names, by default Jira's defaults. An issue moves
 * only through a transition its workflow offers, and never backwards (a rerun of an old pipeline
 * does not reopen a done request). A rejected request goes to the rejected status (default Done)
 * and gets the label {@code castle-rejected}.
 */
public final class JiraRequests {

    /** Where a request stands, in order. */
    public enum Stage {
        REQUESTED, IN_PROGRESS, AWAITING_APPROVAL, DONE, REJECTED;

        /** As written in the profile and on the command line, such as {@code awaiting-approval}. */
        public String id() {
            return name().toLowerCase(Locale.ROOT).replace('_', '-');
        }

        public static Stage parse(String s) {
            return Stage.valueOf(s.strip().toUpperCase(Locale.ROOT).replace('-', '_'));
        }
    }

    public static final String REJECTED_LABEL = "castle-rejected";

    /** Jira's default status names for a new team-managed Kanban project. */
    public static Map<Stage, String> defaultStatuses() {
        Map<Stage, String> m = new EnumMap<>(Stage.class);
        m.put(Stage.REQUESTED, "To Do");
        m.put(Stage.IN_PROGRESS, "In Progress");
        m.put(Stage.AWAITING_APPROVAL, "In Review");
        m.put(Stage.DONE, "Done");
        m.put(Stage.REJECTED, "Done");
        return m;
    }

    private final JiraApi api;
    private final Map<Stage, String> statuses;

    /** @param statuses overrides for some stages; the rest keep Jira's defaults */
    public JiraRequests(JiraApi api, Map<Stage, String> statuses) {
        this.api = api;
        this.statuses = defaultStatuses();
        if (statuses != null) {
            this.statuses.putAll(statuses);
        }
    }

    /** Issue keys of {@code project} mentioned in {@code text}, in order, without repeats. */
    public static List<String> keys(String text, String project) {
        if (text == null) {
            return List.of();
        }
        Matcher m = Pattern.compile("(?<![A-Za-z0-9])(" + Pattern.quote(project) + "-[1-9][0-9]*)(?![0-9])",
                Pattern.CASE_INSENSITIVE).matcher(text);
        LinkedHashSet<String> out = new LinkedHashSet<>();
        while (m.find()) {
            out.add(m.group(1).toUpperCase(Locale.ROOT));
        }
        return new ArrayList<>(out);
    }

    /**
     * Brings one request up to date.
     *
     * @param mrRef the merge request, such as {@code group/project!7}; one Castle comment per merge request
     * @param markdown the comment, without the marker line
     * @return a line for the job log
     */
    public String sync(String key, Stage stage, String mrRef, String markdown) throws Exception {
        List<String> said = new ArrayList<>();
        JiraApi.Issue issue = api.get(key);
        String target = statuses.get(stage);
        Stage current = stageOf(issue.status());
        if (!issue.status().equalsIgnoreCase(target) && current != null && current.ordinal() > stage.ordinal()
                && stage != Stage.REJECTED) {
            // An older pipeline than what the ticket already shows: change nothing, not even the comment.
            return key + " (" + stage.id() + "): left in " + issue.status() + " (not moving back to " + target
                    + "; comment unchanged)";
        }

        String marker = "castle-request mr=" + mrRef;
        JsonNode body = Adf.fromMarkdown("<!-- " + marker + " -->\n" + markdown, false);
        Optional<JiraApi.Comment> mine = api.comments(key).stream()
                .filter(c -> IssueMarkers.contains(Adf.toText(c.body()), marker)).findFirst();
        if (mine.isEmpty()) {
            api.comment(key, body);
            said.add("commented");
        } else if (!Adf.toText(mine.get().body()).equals(Adf.toText(body))) {
            api.updateComment(key, mine.get().id(), body);
            said.add("comment updated");
        }

        if (issue.status().equalsIgnoreCase(target)) {
            said.add("already " + issue.status());
        } else {
            Optional<JiraApi.Transition> t = api.transitions(key).stream()
                    .filter(x -> x.to().equalsIgnoreCase(target)).findFirst();
            if (t.isPresent()) {
                api.transition(key, t.get().id());
                said.add("moved " + issue.status() + " -> " + t.get().to());
            } else {
                said.add("no transition from " + issue.status() + " to " + target + "; left as is");
            }
        }
        if (stage == Stage.REJECTED && !issue.labels().contains(REJECTED_LABEL)) {
            api.addLabels(key, List.of(REJECTED_LABEL));
            said.add("labelled " + REJECTED_LABEL);
        }
        return key + " (" + stage.id() + "): " + String.join("; ", said);
    }

    /** The furthest stage whose status is this one, or null for a status Castle doesn't map. */
    private Stage stageOf(String status) {
        Stage found = null;
        for (Stage s : Stage.values()) {
            if (s != Stage.REJECTED && statuses.get(s).equalsIgnoreCase(status)) {
                found = s;
            }
        }
        return found;
    }
}
