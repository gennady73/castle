package io.github.gennady73.castle.topology;

import java.util.List;
import java.util.Map;

/**
 * A neutral picture of who produces and consumes what (ADR 0015): teams, services, topics, the
 * links between them with the principal and group each client uses, what a change adds or
 * removes, and where its approvals stand. Renderers turn it into Mermaid, JSON or any other
 * format. Every list is sorted, so the same input always gives the same output.
 *
 * @param formatVersion version of this structure as written by the JSON renderer
 * @param environment the catalog's environment, if known
 * @param approvalOutcome {@code MERGEABLE}, {@code WAITING} or {@code BLOCKED}, or null when no
 *        approval result was given
 */
public record Topology(
        int formatVersion,
        String environment,
        List<Team> teams,
        List<Service> services,
        List<Topic> topics,
        List<Link> links,
        String approvalOutcome,
        List<Approval> approvals) {

    public static final int FORMAT_VERSION = 1;

    public Topology {
        teams = List.copyOf(teams);
        services = List.copyOf(services);
        topics = List.copyOf(topics);
        links = List.copyOf(links);
        approvals = approvals == null ? List.of() : List.copyOf(approvals);
    }

    /** What a change does to an element. Without base models everything is {@code SAME}. */
    public enum Change { SAME, ADDED, REMOVED }

    /** Which way a link goes. */
    public enum Direction { PRODUCES, CONSUMES }

    /** A team that owns a service or a topic. Name is null when the catalog does not know it. */
    public record Team(String id, String name) {
    }

    /** A service, from one model's {@code info}. */
    public record Service(String id, String version, String owner, String environment, Change change) {
    }

    /**
     * A Kafka topic.
     *
     * @param owner the owning team: the catalog's owner, else the team whose prefix matches, else
     *        the owner of a service that produces it
     * @param settings partitions, replicas and topic configuration, sorted by key
     * @param messages message ids carried on the topic
     * @param catalogOnly true when no model in scope declares the topic, only the catalog
     */
    public record Topic(String name, String owner, String classification, Map<String, Object> settings,
            List<String> messages, boolean catalogOnly, Change change) {
    }

    /**
     * A service producing to or consuming from a topic.
     *
     * @param principal the Kafka principal the ACL is granted to
     * @param group the consumer group, for consumers that declare one
     * @param messagesPerSecond the declared rate, or null
     */
    public record Link(String service, String topic, Direction direction, String principal, String group,
            Object messagesPerSecond, Change change) {
    }

    /** One required approval and who gave it, if anyone. */
    public record Approval(String control, String team, String reason, String satisfiedBy) {
        public boolean satisfied() {
            return satisfiedBy != null;
        }
    }
}
