package io.github.gennady73.castle.topology;

import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.topology.Topology.Approval;
import io.github.gennady73.castle.topology.Topology.Change;
import io.github.gennady73.castle.topology.Topology.Direction;
import io.github.gennady73.castle.topology.Topology.Link;
import io.github.gennady73.castle.topology.Topology.Service;
import io.github.gennady73.castle.topology.Topology.Team;
import io.github.gennady73.castle.topology.Topology.Topic;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Builds a {@link Topology} from models, the models before a change, the catalog and an
 * approval result. Pure: no files, no network.
 */
public final class TopologyBuilder {

    private TopologyBuilder() {
    }

    /**
     * @param models the models in scope: one service for a change view, every service for a
     *        catalog view
     * @param baseModels the same services before the change, to mark additions and removals; null
     *        when there is no change to show
     * @param catalog what already exists; topics it knows that no model declares are included
     *        only when {@code includeCatalogTopics} is true
     * @param approvals the approval result for the change, or null
     */
    public static Topology build(List<CastleModel> models, List<CastleModel> baseModels, Catalog catalog,
            ApprovalResult approvals, boolean includeCatalogTopics) {
        Catalog cat = catalog == null ? Catalog.EMPTY : catalog;
        Graph now = Graph.of(models);
        Graph before = baseModels == null ? null : Graph.of(baseModels);

        // Services
        Map<String, Service> services = new TreeMap<>();
        now.services.forEach((id, info) -> services.put(id, new Service(id, info.version(), info.owner(),
                info.environment(), before == null || before.services.containsKey(id) ? Change.SAME : Change.ADDED)));
        if (before != null) {
            before.services.forEach((id, info) -> services.computeIfAbsent(id, k -> new Service(id, info.version(),
                    info.owner(), info.environment(), Change.REMOVED)));
        }

        // Links
        Map<String, Link> links = new TreeMap<>();
        now.links.forEach((k, l) -> links.put(k, withChange(l,
                before == null || before.links.containsKey(k) ? Change.SAME : Change.ADDED)));
        if (before != null) {
            before.links.forEach((k, l) -> links.computeIfAbsent(k, x -> withChange(l, Change.REMOVED)));
        }

        // Topics
        Set<String> names = new TreeSet<>(now.channels.keySet());
        if (before != null) {
            names.addAll(before.channels.keySet());
        }
        if (includeCatalogTopics) {
            cat.topics().forEach(t -> names.add(t.name()));
        }
        Map<String, Topic> topics = new TreeMap<>();
        for (String name : names) {
            List<CastleModel.Channel> declared = now.channels.getOrDefault(name, List.of());
            List<CastleModel.Channel> declaredBefore = before == null ? List.of() : before.channels.getOrDefault(name, List.of());
            Optional<Catalog.Topic> known = cat.topic(name);
            Change change;
            if (before == null) {
                change = Change.SAME;
            } else if (!declared.isEmpty()) {
                change = declaredBefore.isEmpty() && known.isEmpty() ? Change.ADDED : Change.SAME;
            } else if (!declaredBefore.isEmpty()) {
                change = Change.REMOVED;
            } else {
                change = Change.SAME;
            }
            List<CastleModel.Channel> source = declared.isEmpty() ? declaredBefore : declared;
            Graph g = declared.isEmpty() ? before : now;
            String owner = known.map(Catalog.Topic::owner)
                    .or(() -> ownerByPrefix(name, cat))
                    .or(() -> g == null ? Optional.empty() : g.producerOwner(name))
                    .orElse(null);
            String classification = source.stream().map(CastleModel.Channel::classification)
                    .filter(Objects::nonNull).findFirst()
                    .or(() -> known.map(Catalog.Topic::classification)).orElse(null);
            Map<String, Object> settings = new TreeMap<>();
            source.stream().filter(c -> !c.topicSettings().isEmpty()).findFirst()
                    .ifPresent(c -> settings.putAll(c.topicSettings()));
            if (settings.isEmpty()) {
                known.map(Catalog.Topic::partitions).ifPresent(p -> settings.put("partitions", p));
            }
            Set<String> messages = new TreeSet<>();
            source.forEach(c -> c.messages().forEach(m -> messages.add(m.id())));
            topics.put(name, new Topic(name, owner, classification, settings, List.copyOf(messages),
                    source.isEmpty(), change));
        }

        // Teams: every owner that appears, named from the catalog when it knows them
        Set<String> teamIds = new TreeSet<>();
        services.values().forEach(s -> addIfPresent(teamIds, s.owner()));
        topics.values().forEach(t -> addIfPresent(teamIds, t.owner()));
        List<Approval> approvalList = new ArrayList<>();
        if (approvals != null) {
            approvals.items().forEach(i -> {
                approvalList.add(new Approval(i.control(), i.team(), i.reason(), i.satisfiedBy()));
            });
            approvalList.sort(Comparator.comparing(Approval::team, Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(Approval::control, Comparator.nullsLast(Comparator.naturalOrder())));
        }
        List<Team> teams = teamIds.stream()
                .map(id -> new Team(id, cat.team(id).map(Catalog.Team::name).orElse(null)))
                .toList();

        return new Topology(Topology.FORMAT_VERSION, cat.environment(), teams, List.copyOf(services.values()),
                List.copyOf(topics.values()), List.copyOf(links.values()),
                approvals == null ? null : approvals.outcome().name(), approvalList);
    }

    private static void addIfPresent(Set<String> set, String value) {
        if (value != null && !value.isBlank()) {
            set.add(value);
        }
    }

    private static Optional<String> ownerByPrefix(String topic, Catalog catalog) {
        return catalog.teams().stream()
                .filter(t -> t.prefixes().stream().anyMatch(p -> !p.isEmpty() && topic.startsWith(p)))
                .max(Comparator.comparingInt(t -> t.prefixes().stream()
                        .filter(topic::startsWith).mapToInt(String::length).max().orElse(0)))
                .map(Catalog.Team::id);
    }

    private static Link withChange(Link l, Change c) {
        return new Link(l.service(), l.topic(), l.direction(), l.principal(), l.group(), l.messagesPerSecond(), c);
    }

    /** What a set of models declares, keyed for comparison. */
    private static final class Graph {
        final Map<String, CastleModel.Info> services = new LinkedHashMap<>();
        final Map<String, List<CastleModel.Channel>> channels = new LinkedHashMap<>();
        final Map<String, Link> links = new LinkedHashMap<>();

        static Graph of(List<CastleModel> models) {
            Graph g = new Graph();
            for (CastleModel m : models) {
                String service = serviceId(m);
                g.services.put(service, m.info());
                for (CastleModel.Channel ch : m.channels()) {
                    if (ch.address() != null) {
                        g.channels.computeIfAbsent(ch.address(), k -> new ArrayList<>()).add(ch);
                    }
                }
                for (CastleModel.Operation op : m.operations()) {
                    if (op.channelId() == null || !(op.isSend() || op.isReceive())) {
                        continue;
                    }
                    m.channel(op.channelId()).map(CastleModel.Channel::address).ifPresent(topic -> {
                        Direction d = op.isSend() ? Direction.PRODUCES : Direction.CONSUMES;
                        g.links.put(service + "|" + d + "|" + topic, new Link(service, topic, d, op.principal(),
                                op.group(), op.rates().get("messagesPerSecond"), Change.SAME));
                    });
                }
            }
            return g;
        }

        Optional<String> producerOwner(String topic) {
            return links.values().stream()
                    .filter(l -> l.topic().equals(topic) && l.direction() == Direction.PRODUCES)
                    .map(l -> services.get(l.service()))
                    .filter(Objects::nonNull)
                    .map(CastleModel.Info::owner)
                    .filter(Objects::nonNull)
                    .sorted()
                    .findFirst();
        }
    }

    static String serviceId(CastleModel m) {
        return Optional.ofNullable(m.info()).map(CastleModel.Info::title).filter(t -> !t.isBlank()).orElse("service");
    }
}
