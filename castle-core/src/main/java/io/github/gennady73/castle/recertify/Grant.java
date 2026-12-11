package io.github.gennady73.castle.recertify;

import java.util.List;

/**
 * One access grant as it stands in Git: a principal's ACL on a resource, from a Strimzi
 * {@code KafkaUser}.
 *
 * @param principal     the KafkaUser's name
 * @param requestedBy   the team that owns the KafkaUser ({@code castle.io/owner} label), or null
 * @param resourceType  {@code topic} or {@code group}
 * @param resource      the topic or group name
 * @param patternType   {@code literal} or {@code prefix}
 * @param operations    such as Read, Write, Describe
 * @param source        the file it came from, for the report
 */
public record Grant(String principal, String requestedBy, String resourceType, String resource, String patternType,
        List<String> operations, String source) {

    public Grant {
        operations = operations == null ? List.of() : List.copyOf(operations);
    }
}
