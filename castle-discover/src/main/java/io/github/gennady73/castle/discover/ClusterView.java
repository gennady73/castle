package io.github.gennady73.castle.discover;

import java.util.List;
import java.util.Map;

/** What discovery needs to know about a running cluster. Implemented over the Kafka Admin API. */
public interface ClusterView {

    /** A topic and its settings that differ from the broker defaults. */
    record TopicInfo(String name, int partitions, int replicas, Map<String, String> nonDefaultConfigs) {
    }

    /** One ACL binding, flattened. */
    record AclInfo(String principal, String resourceType, String patternType, String resourceName,
            String operation, String permission) {
    }

    /** User topics, without Kafka's internal ones. */
    List<TopicInfo> topics() throws Exception;

    /** All ACLs, or an empty list when the cluster has no authorizer. */
    List<AclInfo> acls() throws Exception;

    /**
     * The newest record timestamp per topic, from the Admin API's max-timestamp offsets; a topic
     * that holds no records is missing from the map. Used by {@code unused-resources}.
     */
    default Map<String, java.time.Instant> lastWrites(List<String> topics) throws Exception {
        throw new UnsupportedOperationException("lastWrites");
    }

    /** Topics that a consumer group with live members is assigned to right now. */
    default java.util.Set<String> consumedTopics() throws Exception {
        throw new UnsupportedOperationException("consumedTopics");
    }

    /** Problems that did not stop discovery, such as "no authorizer". */
    List<String> warnings();
}
