package io.github.gennady73.castle.catalog.build;

import io.github.gennady73.castle.catalog.Catalog;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Collects facts from sources and produces a sorted, stable {@link Catalog}. */
public final class CatalogBuilder {

    /** A team as sources build it up. {@code group} is the forge group or team to read members from. */
    public static final class TeamDraft {
        final String id;
        String name;
        String group;
        final Set<String> prefixes = new LinkedHashSet<>();
        final Set<String> members = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

        TeamDraft(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }

        public String group() {
            return group;
        }
    }

    private final Map<String, TeamDraft> teams = new TreeMap<>();
    private final Map<String, Catalog.Topic> topics = new TreeMap<>();
    private final Set<String> subjects = new TreeSet<>();
    private final List<String> warnings = new ArrayList<>();
    private final List<Catalog.BreakGlass> breakGlass = new ArrayList<>();

    public void replaceTeam(String id, String name, List<String> prefixes, List<String> members) {
        TeamDraft t = new TeamDraft(id);
        t.name = name;
        t.prefixes.addAll(prefixes);
        t.members.addAll(members);
        teams.put(id, t);
    }

    public void replaceTopic(Catalog.Topic topic) {
        topics.put(topic.name(), topic);
    }

    public void removeTopic(String name) {
        topics.remove(name);
    }

    public void recordBreakGlass(Catalog.BreakGlass entry) {
        breakGlass.add(entry);
    }

    private java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);

    /** The date break-glass expiry is checked against. Set from the build time. */
    public void today(java.time.LocalDate date) {
        this.today = date;
    }

    public java.time.LocalDate today() {
        return today;
    }

    public TeamDraft team(String id) {
        return teams.computeIfAbsent(id, TeamDraft::new);
    }

    public List<TeamDraft> teams() {
        return List.copyOf(teams.values());
    }

    public void addTeam(String id, String name, String group, List<String> prefixes, List<String> members) {
        TeamDraft t = team(id);
        if (name != null) {
            t.name = name;
        }
        if (group != null) {
            t.group = group;
        }
        t.prefixes.addAll(prefixes);
        t.members.addAll(members);
    }

    public void addMembers(String teamId, List<String> logins) {
        team(teamId).members.addAll(logins);
    }

    public void addTopic(Catalog.Topic topic) {
        Catalog.Topic previous = topics.put(topic.name(), topic);
        if (previous != null && !previous.equals(topic)) {
            warn("Topic '" + topic.name() + "' is defined more than once with different settings; using the last one");
        }
    }

    public void addSubject(String subject) {
        subjects.add(subject);
    }

    public void warn(String message) {
        warnings.add(message);
    }

    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    public Catalog build(String generatedAt, String environment) {
        List<String> finalWarnings = new ArrayList<>(warnings);
        for (Catalog.Topic t : topics.values()) {
            if (t.owner() != null && !teams.containsKey(t.owner())) {
                finalWarnings.add("Topic '" + t.name() + "' is owned by '" + t.owner() + "', which is not in teams.yaml");
            }
        }
        for (TeamDraft t : teams.values()) {
            if (t.members.isEmpty()) {
                finalWarnings.add("Team '" + t.id + "' has no members, so nobody can approve for it");
            }
        }
        List<Catalog.Team> teamList = teams.values().stream()
                .map(t -> new Catalog.Team(t.id, t.name, List.copyOf(t.prefixes), List.copyOf(t.members)))
                .sorted(Comparator.comparing(Catalog.Team::id))
                .toList();
        return new Catalog(generatedAt, environment, teamList, List.copyOf(topics.values()),
                List.copyOf(subjects), finalWarnings, List.copyOf(breakGlass));
    }
}
