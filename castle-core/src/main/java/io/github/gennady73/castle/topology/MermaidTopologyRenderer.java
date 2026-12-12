package io.github.gennady73.castle.topology;

import io.github.gennady73.castle.diagram.View;
import io.github.gennady73.castle.topology.Topology.Approval;
import io.github.gennady73.castle.topology.Topology.Change;
import io.github.gennady73.castle.topology.Topology.Link;
import io.github.gennady73.castle.topology.Topology.Service;
import io.github.gennady73.castle.topology.Topology.Team;
import io.github.gennady73.castle.topology.Topology.Topic;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Renders a topology as a Mermaid flowchart that GitHub and GitLab show inline. Services and
 * topics are grouped by the team that owns them. Edges carry the principal, the consumer group
 * and the rate. Topic labels follow the KSTD label conventions (ADR 0004). With base models,
 * additions are green and removals dashed red; topics only the catalog knows are grey. With an
 * approval result, a team box is amber while its approval is missing and green once given.
 */
public final class MermaidTopologyRenderer implements TopologyRenderer {

    @Override
    public String format() {
        return "mermaid";
    }

    @Override
    public String fileExtension() {
        return "mmd";
    }

    @Override
    public String render(Topology t, Options options) {
        View view = options == null ? View.SIMPLE : options.view();
        StringBuilder sb = new StringBuilder("flowchart LR\n");

        Map<String, String> serviceIds = new HashMap<>();
        Map<String, String> topicIds = new HashMap<>();
        for (int i = 0; i < t.services().size(); i++) {
            serviceIds.put(t.services().get(i).id(), "s" + i);
        }
        for (int i = 0; i < t.topics().size(); i++) {
            topicIds.put(t.topics().get(i).name(), "t" + i);
        }

        // Team boxes, in team order, then everything without an owner
        Map<String, String> teamBoxes = new LinkedHashMap<>();
        for (int i = 0; i < t.teams().size(); i++) {
            Team team = t.teams().get(i);
            List<Service> services = t.services().stream().filter(s -> team.id().equals(s.owner())).toList();
            List<Topic> topics = t.topics().stream().filter(x -> team.id().equals(x.owner())).toList();
            if (services.isEmpty() && topics.isEmpty()) {
                continue;
            }
            String box = "g" + i;
            teamBoxes.put(team.id(), box);
            String title = team.name() == null ? team.id() : team.name() + " (" + team.id() + ")";
            sb.append("  subgraph ").append(box).append("[\"").append(esc(title)).append("\"]\n");
            services.forEach(s -> service(sb, "    ", serviceIds.get(s.id()), s));
            topics.forEach(x -> topic(sb, "    ", topicIds.get(x.name()), x, view));
            sb.append("  end\n");
        }
        t.services().stream().filter(s -> s.owner() == null || !teamBoxes.containsKey(s.owner()))
                .forEach(s -> service(sb, "  ", serviceIds.get(s.id()), s));
        t.topics().stream().filter(x -> x.owner() == null || !teamBoxes.containsKey(x.owner()))
                .forEach(x -> topic(sb, "  ", topicIds.get(x.name()), x, view));

        // Edges
        List<Integer> added = new ArrayList<>();
        List<Integer> removed = new ArrayList<>();
        int index = 0;
        for (Link l : t.links()) {
            String s = serviceIds.get(l.service());
            String x = topicIds.get(l.topic());
            if (s == null || x == null) {
                continue;
            }
            String from = l.direction() == Topology.Direction.PRODUCES ? s : x;
            String to = l.direction() == Topology.Direction.PRODUCES ? x : s;
            String label = linkLabel(l);
            sb.append("  ").append(from).append(l.change() == Change.REMOVED ? " -.->" : " -->");
            if (!label.isEmpty()) {
                sb.append("|\"").append(esc(label)).append("\"|");
            }
            sb.append(' ').append(to).append('\n');
            if (l.change() == Change.ADDED) {
                added.add(index);
            } else if (l.change() == Change.REMOVED) {
                removed.add(index);
            }
            index++;
        }

        // Approvals
        if (t.approvalOutcome() != null) {
            StringBuilder a = new StringBuilder("Approvals: ").append(esc(t.approvalOutcome()));
            for (Approval ap : t.approvals()) {
                a.append("<br/>").append(ap.satisfied() ? "#10003; " : "#8987; ")
                        .append(esc(Objects.toString(ap.team(), "?")))
                        .append(" <small>(").append(esc(Objects.toString(ap.control(), ""))).append(")");
                if (ap.satisfied()) {
                    a.append(" by ").append(esc(ap.satisfiedBy()));
                }
                a.append("</small>");
            }
            sb.append("  approvals[\"").append(a).append("\"]\n");
        }

        // Styles. Text colours are explicit: fills are light, so text inherited from a dark
        // theme would be unreadable.
        sb.append("  classDef service fill:#eef3ff,stroke:#3b5bdb,color:#1a1a1a\n");
        sb.append("  classDef added fill:#e6f7e6,stroke:#2b8a3e,stroke-width:2px,color:#1a1a1a\n");
        sb.append("  classDef removed fill:#fdecea,stroke:#c92a2a,stroke-dasharray:4 3,color:#1a1a1a\n");
        sb.append("  classDef catalogOnly fill:#f1f3f5,stroke:#868e96,stroke-dasharray:2 2,color:#495057\n");
        sb.append("  classDef approvals fill:#fff9db,stroke:#e67700,color:#1a1a1a\n");
        for (Service s : t.services()) {
            sb.append("  class ").append(serviceIds.get(s.id())).append(' ').append(switch (s.change()) {
                case ADDED -> "added";
                case REMOVED -> "removed";
                case SAME -> "service";
            }).append('\n');
        }
        for (Topic x : t.topics()) {
            String cls = x.change() == Change.ADDED ? "added" : x.change() == Change.REMOVED ? "removed"
                    : x.catalogOnly() ? "catalogOnly" : null;
            if (cls != null) {
                sb.append("  class ").append(topicIds.get(x.name())).append(' ').append(cls).append('\n');
            }
        }
        if (t.approvalOutcome() != null) {
            sb.append("  class approvals approvals\n");
            teamBoxes.forEach((team, box) -> {
                List<Approval> mine = t.approvals().stream().filter(a -> team.equals(a.team())).toList();
                if (!mine.isEmpty()) {
                    boolean done = mine.stream().allMatch(Approval::satisfied);
                    sb.append("  style ").append(box).append(done ? " stroke:#2b8a3e,stroke-width:2px"
                            : " stroke:#e67700,stroke-width:3px,stroke-dasharray:6 3").append('\n');
                }
            });
        }
        for (int a : added) {
            sb.append("  linkStyle ").append(a).append(" stroke:#2b8a3e,stroke-width:2px\n");
        }
        for (int r : removed) {
            sb.append("  linkStyle ").append(r).append(" stroke:#c92a2a\n");
        }
        return sb.toString();
    }

    private static void service(StringBuilder sb, String indent, String id, Service s) {
        sb.append(indent).append(id).append("[\"").append(esc(s.id()));
        if (s.environment() != null) {
            sb.append("<br/><small>").append(esc(s.environment())).append("</small>");
        }
        sb.append("\"]\n");
    }

    private static void topic(StringBuilder sb, String indent, String id, Topic x, View view) {
        StringBuilder label = new StringBuilder(esc(x.name()));
        if (view == View.DECISIONS) {
            Object p = x.settings().get("partitions");
            Object r = x.settings().get("replicas");
            List<String> parts = new ArrayList<>();
            if (p != null || r != null) {
                parts.add((p != null ? "p=" + p : "") + (p != null && r != null ? ", " : "") + (r != null ? "r=" + r : ""));
            }
            List<String> cfg = new ArrayList<>();
            x.settings().forEach((k, v) -> {
                if (!k.equals("partitions") && !k.equals("replicas")) {
                    cfg.add(k + "=" + v);
                }
            });
            if (!cfg.isEmpty()) {
                parts.add(String.join(", ", cfg));
            }
            if (!parts.isEmpty()) {
                label.append(" | ").append(esc(String.join(" | ", parts)));
            }
            if (x.classification() != null) {
                label.append("<br/><small>").append(esc(x.classification())).append("</small>");
            }
        }
        for (String m : x.messages()) {
            label.append("<br/><small>v: ").append(esc(m)).append("</small>");
        }
        sb.append(indent).append(id).append("[(\"").append(label).append("\")]\n");
    }

    private static String linkLabel(Link l) {
        List<String> parts = new ArrayList<>();
        if (l.principal() != null) {
            parts.add(l.principal());
        }
        if (l.group() != null) {
            parts.add("group " + l.group());
        }
        if (l.messagesPerSecond() != null) {
            parts.add(l.messagesPerSecond() + " msg/s");
        }
        return String.join(", ", parts);
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("\"", "#quot;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
