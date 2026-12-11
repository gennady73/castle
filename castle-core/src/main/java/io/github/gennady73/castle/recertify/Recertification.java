package io.github.gennady73.castle.recertify;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.policy.Profile;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The {@code access-recertified} control (level 5, data owner): who can read or write each team's
 * topics, grouped by the owning team, so the owner can confirm each grant again. Report only:
 * nothing here revokes access. A pure function of the grants in Git, the catalog and the profile.
 */
public final class Recertification {

    /** Marker in each issue body, so a later run finds the issue again whatever its title becomes. */
    public static final String MARKER = "<!-- castle-recertify team=%s -->";

    private Recertification() {
    }

    /** One grant on one of the team's topics. */
    public record Item(String topic, String classification, String principal, String requestedBy,
            List<String> operations, List<String> groups) {
    }

    /** What one owning team is asked to confirm, and how often. */
    public record TeamReview(String team, int periodDays, List<Item> items) {

        public String title() {
            return "Castle access recertification: " + (team == null ? "topics without an owner" : team);
        }

        public String marker() {
            return String.format(MARKER, team);
        }
    }

    /**
     * Groups topic grants by the team that owns the topic in the catalog. A team's period is the
     * shortest over its topics' classifications ({@code recertify} in the profile). Grants on
     * topics the catalog doesn't know, or that have no owner, are returned under the team
     * {@code null}, for the platform team. Grants to the owning team's own services are left out:
     * the owner asked for them in its own model.
     */
    public static List<TeamReview> reviews(List<Grant> grants, Catalog catalog, Profile profile) {
        Map<String, Map<String, Item>> byTeam = new TreeMap<>((a, b) -> a == null ? (b == null ? 0 : 1)
                : b == null ? -1 : a.compareTo(b));
        Map<String, List<String>> groupsByPrincipal = new TreeMap<>();
        for (Grant g : grants) {
            if ("group".equals(g.resourceType())) {
                groupsByPrincipal.computeIfAbsent(g.principal(), k -> new ArrayList<>()).add(g.resource());
            }
        }
        for (Grant g : grants) {
            if (!"topic".equals(g.resourceType())) {
                continue;
            }
            Optional<Catalog.Topic> topic = catalog.topic(g.resource());
            String owner = topic.map(Catalog.Topic::owner).orElse(null);
            String classification = topic.map(Catalog.Topic::classification).orElse(null);
            if (owner != null && owner.equals(g.requestedBy())) {
                continue; // the team's own services: the owner granted them by writing the model
            }
            String key = g.resource() + "\u0000" + g.principal();
            Map<String, Item> items = byTeam.computeIfAbsent(owner, k -> new TreeMap<>());
            Item existing = items.get(key);
            List<String> ops = new ArrayList<>(existing == null ? List.of() : existing.operations());
            for (String op : g.operations()) {
                if (!ops.contains(op)) {
                    ops.add(op);
                }
            }
            ops.sort(null);
            boolean reads = ops.contains("Read");
            items.put(key, new Item(g.resource(), classification, g.principal(), g.requestedBy(), List.copyOf(ops),
                    reads ? List.copyOf(groupsByPrincipal.getOrDefault(g.principal(), List.of())) : List.of()));
        }
        List<TeamReview> out = new ArrayList<>();
        byTeam.forEach((team, items) -> {
            int period = items.values().stream().mapToInt(i -> profile.recertify().daysFor(i.classification()))
                    .min().orElse(profile.recertify().days());
            out.add(new TeamReview(team, period, List.copyOf(items.values())));
        });
        return out;
    }

    /** The issue body: one checkbox per grant, grouped by topic. */
    public static String markdown(TeamReview r) {
        StringBuilder sb = new StringBuilder();
        sb.append(r.marker()).append("\n");
        sb.append("### ").append(r.title())
                .append("\n\n");
        sb.append("Every ").append(r.periodDays()).append(" days the data owner confirms who can use the team's topics. ")
                .append("Tick each grant to keep it, then close this issue. ")
                .append("To remove a grant, change the model that requests it. Castle revokes nothing by itself.\n");
        String topic = null;
        for (Item i : r.items()) {
            if (!i.topic().equals(topic)) {
                topic = i.topic();
                sb.append("\n**").append(topic).append("**").append(i.classification() == null ? "" : " (" + i.classification() + ")")
                        .append("\n\n");
            }
            sb.append("- [ ] `").append(i.principal()).append("`");
            if (i.requestedBy() != null) {
                sb.append(" (").append(i.requestedBy()).append(")");
            }
            sb.append(": ").append(String.join(", ", i.operations()));
            if (!i.groups().isEmpty()) {
                sb.append("; group ").append(i.groups().stream().map(g -> "`" + g + "`").reduce((a, b) -> a + ", " + b).orElse(""));
            }
            sb.append("\n");
        }
        return sb.toString();
    }
}
