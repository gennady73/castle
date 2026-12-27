package io.github.gennady73.castle.model;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The parts of an AsyncAPI document with Castle extensions that the core reads. Every element
 * keeps the JSON Pointer it came from, so findings can point at source lines.
 */
public record CastleModel(
        String asyncapiVersion,
        Info info,
        List<Channel> channels,
        List<Operation> operations,
        String hash) {

    public record Info(
            String title,
            String version,
            String owner,
            String environment,
            Integer requestedLevel,
            String pointer) {
    }

    /**
     * @param topicSettings partitions, replicas and topic configuration (such as
     *        {@code retention.ms}): the standard {@code bindings.kafka} first, then
     *        {@code x-castle-overrides}, which wins for the same key
     * @param settingPointers where each topic setting came from, for findings
     */
    public record Channel(
            String id,
            String address,
            String purpose,
            String classification,
            Map<String, Object> topicSettings,
            Map<String, String> settingPointers,
            List<Message> messages,
            String pointer) {
    }

    /** @param hasKey whether the message, or one of its traits, sets the standard {@code bindings.kafka.key} */
    public record Message(String id, String schemaFormat, String schemaRef, boolean hasPayload, boolean hasKey,
            String pointer) {
    }

    public record Operation(
            String id,
            String action,
            String channelId,
            Map<String, Object> rates,
            String principal,
            String group,
            String pointer) {

        public boolean isSend() {
            return "send".equals(action);
        }

        public boolean isReceive() {
            return "receive".equals(action);
        }
    }

    public Optional<Channel> channel(String id) {
        return channels.stream().filter(c -> c.id().equals(id)).findFirst();
    }

    public Optional<Channel> channelByAddress(String address) {
        return channels.stream().filter(c -> address != null && address.equals(c.address())).findFirst();
    }

    public List<Operation> operationsOn(String channelId) {
        return operations.stream().filter(o -> channelId.equals(o.channelId())).toList();
    }
}
