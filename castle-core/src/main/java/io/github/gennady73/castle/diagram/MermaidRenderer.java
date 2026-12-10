package io.github.gennady73.castle.diagram;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.model.CastleModel;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Renders a model as a Mermaid flowchart that GitHub and GitLab show inline in a merge request.
 * Topic labels follow the KSTD label conventions ({@code name | p=12, r=3 | retention=...} and
 * {@code k: / v:}) without KSTD's shapes.
 *
 * <p>With a base model, topics and edges that the change adds are marked green and those it
 * removes are shown dashed in red.
 */
public final class MermaidRenderer {

    private MermaidRenderer() {
    }

    private enum Change { SAME, ADDED, REMOVED }

    private record Edge(String from, String to, String label, Change change) {
    }

    public static String render(CastleModel model, CastleModel base, View view, Catalog catalog) {
        StringBuilder sb = new StringBuilder();
        sb.append("flowchart LR\n");

        String appId = "app";
        String title = Optional.ofNullable(model.info().title()).orElse("service");
        String owner = Optional.ofNullable(model.info().owner()).orElse("no owner");
        sb.append("  ").append(appId).append("[\"").append(esc(title)).append("<br/><small>owner: ")
                .append(esc(owner)).append("</small>\"]\n");

        Map<String, CastleModel.Channel> topics = new LinkedHashMap<>();
        Map<String, Change> topicChange = new LinkedHashMap<>();
        for (CastleModel.Channel ch : model.channels()) {
            String key = key(ch);
            topics.put(key, ch);
            topicChange.put(key, base == null || base.channelByAddress(ch.address()).isPresent()
                    || base.channel(ch.id()).isPresent() ? Change.SAME : Change.ADDED);
        }
        if (base != null) {
            for (CastleModel.Channel ch : base.channels()) {
                if (model.channelByAddress(ch.address()).isEmpty() && model.channel(ch.id()).isEmpty()) {
                    topics.put(key(ch), ch);
                    topicChange.put(key(ch), Change.REMOVED);
                }
            }
        }

        Map<String, String> nodeIds = new LinkedHashMap<>();
        int i = 0;
        for (Map.Entry<String, CastleModel.Channel> e : topics.entrySet()) {
            String id = "t" + (i++);
            nodeIds.put(e.getKey(), id);
            sb.append("  ").append(id).append("[(\"").append(topicLabel(e.getValue(), view, catalog, model))
                    .append("\")]\n");
        }

        List<Edge> edges = new ArrayList<>();
        Set<String> current = new LinkedHashSet<>();
        for (CastleModel.Operation op : model.operations()) {
            model.channel(String.valueOf(op.channelId())).ifPresent(ch -> {
                String edgeKey = op.action() + "|" + key(ch);
                current.add(edgeKey);
                boolean existed = base != null && base.operations().stream().anyMatch(b ->
                        b.action() != null && b.action().equals(op.action())
                                && base.channel(String.valueOf(b.channelId())).map(MermaidRenderer::key)
                                        .filter(key(ch)::equals).isPresent());
                Change c = base == null || existed ? Change.SAME : Change.ADDED;
                edges.add(edge(op, appId, nodeIds.get(key(ch)), c));
            });
        }
        if (base != null) {
            for (CastleModel.Operation op : base.operations()) {
                base.channel(String.valueOf(op.channelId())).ifPresent(ch -> {
                    if (!current.contains(op.action() + "|" + key(ch))) {
                        edges.add(edge(op, appId, nodeIds.get(key(ch)), Change.REMOVED));
                    }
                });
            }
        }

        int edgeIndex = 0;
        List<Integer> added = new ArrayList<>();
        List<Integer> removed = new ArrayList<>();
        for (Edge edge : edges) {
            if (edge.to == null || edge.from == null) {
                continue;
            }
            String arrow = edge.change == Change.REMOVED ? "-.->" : "-->";
            sb.append("  ").append(edge.from).append(' ').append(arrow);
            if (!edge.label.isEmpty()) {
                sb.append("|\"").append(esc(edge.label)).append("\"|");
            }
            sb.append(' ').append(edge.to).append('\n');
            if (edge.change == Change.ADDED) {
                added.add(edgeIndex);
            } else if (edge.change == Change.REMOVED) {
                removed.add(edgeIndex);
            }
            edgeIndex++;
        }

        // Text colours are set explicitly: the fills are light, so text inherited from a dark
        // theme would be unreadable.
        sb.append("  classDef app fill:#eef3ff,stroke:#3b5bdb,color:#1a1a1a\n");
        sb.append("  classDef added fill:#e6f7e6,stroke:#2b8a3e,stroke-width:2px,color:#1a1a1a\n");
        sb.append("  classDef removed fill:#fdecea,stroke:#c92a2a,stroke-dasharray:4 3,color:#1a1a1a\n");
        sb.append("  class ").append(appId).append(" app\n");
        for (Map.Entry<String, Change> e : topicChange.entrySet()) {
            if (e.getValue() == Change.ADDED) {
                sb.append("  class ").append(nodeIds.get(e.getKey())).append(" added\n");
            } else if (e.getValue() == Change.REMOVED) {
                sb.append("  class ").append(nodeIds.get(e.getKey())).append(" removed\n");
            }
        }
        for (int a : added) {
            sb.append("  linkStyle ").append(a).append(" stroke:#2b8a3e,stroke-width:2px\n");
        }
        for (int r : removed) {
            sb.append("  linkStyle ").append(r).append(" stroke:#c92a2a\n");
        }
        return sb.toString();
    }

    private static Edge edge(CastleModel.Operation op, String appId, String topicId, Change change) {
        String label = rateLabel(op);
        return op.isSend() ? new Edge(appId, topicId, label, change) : new Edge(topicId, appId, label, change);
    }

    private static String key(CastleModel.Channel ch) {
        return ch.address() != null ? ch.address() : "#" + ch.id();
    }

    private static String topicLabel(CastleModel.Channel ch, View view, Catalog catalog, CastleModel model) {
        StringBuilder label = new StringBuilder(esc(Optional.ofNullable(ch.address()).orElse(ch.id())));
        Optional<Catalog.Topic> existing = Optional.ofNullable(ch.address()).flatMap(catalog::topic);
        if (view == View.DECISIONS) {
            List<String> parts = new ArrayList<>();
            Object p = ch.topicSettings().get("partitions");
            Object r = ch.topicSettings().get("replicas");
            if (p != null || r != null) {
                parts.add((p != null ? "p=" + p : "") + (p != null && r != null ? ", " : "") + (r != null ? "r=" + r : ""));
            }
            List<String> cfg = new ArrayList<>();
            ch.topicSettings().forEach((k, v) -> {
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
            if (ch.classification() != null) {
                label.append("<br/><small>").append(esc(ch.classification())).append("</small>");
            }
        }
        for (CastleModel.Message m : ch.messages()) {
            label.append("<br/><small>v: ").append(esc(m.id())).append("</small>");
        }
        existing.filter(t -> t.owner() != null && !t.owner().equals(model.info().owner()))
                .ifPresent(t -> label.append("<br/><small>owner: ").append(esc(t.owner())).append("</small>"));
        return label.toString();
    }

    private static String rateLabel(CastleModel.Operation op) {
        Object rate = op.rates().get("messagesPerSecond");
        return rate == null ? op.action() : op.action() + " " + rate + " msg/s";
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("\"", "#quot;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
