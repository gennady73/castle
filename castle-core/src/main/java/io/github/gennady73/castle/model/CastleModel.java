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

    public record Channel(
            String id,
            String address,
            String purpose,
            String classification,
            Map<String, Object> overrides,
            List<Message> messages,
            String pointer) {
    }

    public record Message(String id, String schemaFormat, String schemaRef, boolean hasPayload, String pointer) {
    }

    public record Operation(
            String id,
            String action,
            String channelId,
            Map<String, Object> rates,
            String principal,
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
