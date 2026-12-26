# Model

The model is the single source of truth. Everything else (diagrams, checks,
trial runs, Kubernetes resources) is derived from it.

## Format

An [AsyncAPI](https://www.asyncapi.com/) document with Castle extensions.

- AsyncAPI already describes channels, messages, operations and Kafka bindings,
  and has editor and tooling support.
- Castle adds what AsyncAPI lacks: the governance intents, the expected load,
  and the decisions an architect overrides.

Extensions use the `x-castle` prefix. (The design discussion called them
`x-kaas`; the prefix follows the product name and avoids "Kafka" in identifiers.)

## What the extensions carry

| Field | Where | Intent or purpose |
|---|---|---|
| `x-castle-owner` | info, channel | Ownership: an owner team that must exist in the catalog |
| `x-castle-purpose` | channel | Purpose: why the data exists, in plain words |
| `x-castle-classification` | channel, message | Compliance: for example public, internal, sensitive, secret |
| `x-castle-environment` | info | Target environment, used by `raise_if` rules |
| `x-castle-level` | info | Optional requested level. The computed level is never lower than the profile's |
| `x-castle-rates` | operation | Expected load: messages per second, message size, peak factor, consumer lag target |
| `x-castle-overrides` | channel | Kept for compatibility. Topic settings belong in the standard `bindings.kafka` (below); an override wins for the same key |
| `x-castle-access` | operation | Which client principal reads or writes, and who approved cross-team access |

Topic settings use AsyncAPI's standard Kafka channel binding, so any AsyncAPI tool understands
them: `bindings.kafka.partitions`, `.replicas` and `.topicConfiguration` (for example
`retention.ms`, or `cleanup.policy: [delete, compact]`). Castle's own fields carry only
governance facts that AsyncAPI has no place for.

The message key uses AsyncAPI's standard field too: `bindings.kafka.key` on the message, a schema.
The key picks the partition, so it decides which messages readers see in order. On a topic with
several partitions, `castle check` leaves a notice when a message declares none
(`message-key-declared`, from level 2). When order doesn't matter, say so with
`key: { type: 'null' }`.

The exact schema will be published as a JSON Schema, which also drives code
completion. See [Editor and preview](editor-and-preview.md).

## Defaults and overrides

Most of a streaming design follows from defaults: platform topic defaults,
Kafka Streams internal topics, standard store types. The model stores only the
overrides. A full view can always be regenerated with the defaults filled in.

This keeps the model short enough to review and avoids the problem the KSTD
author warns about: a fully detailed diagram is "error-prone, difficult to
create, and even more challenging to maintain".

## Derived resources

From one model Castle can generate:

- Topic, user and ACL resources for the platform (for example Strimzi
  `KafkaTopic` and `KafkaUser`).
- Schema registry subjects from the message payloads.
- Internal topics and prefix ACLs implied by a Kafka Streams `application.id`.
- Trial-run thresholds from `x-castle-rates`; the `throughput-budget` control already checks
  the peak write load against the profile.
- Diagrams at three levels of detail.

## Sketch

```yaml
asyncapi: 3.0.0
info:
  title: orders-service
  version: 1.0.0
  x-castle-owner: team-orders
  x-castle-environment: prod
channels:
  orderCreated:
    address: orders.order-created.v1
    x-castle-purpose: One event per accepted customer order
    x-castle-classification: internal
    bindings:
      kafka:
        partitions: 12
        topicConfiguration:
          retention.ms: 604800000
    messages:
      orderCreated:
        payload:
          schemaFormat: application/vnd.apache.avro;version=1.9.0
          schema:
            $ref: ./schemas/order-created-v1.avsc
operations:
  publishOrderCreated:
    action: send
    channel:
      $ref: '#/channels/orderCreated'
    x-castle-rates:
      messagesPerSecond: 200
      avgMessageBytes: 1024
      peakFactor: 3
```

This is a sketch, not the final schema. Phase 0 of the [vision](../vision.md)
is to write the real kaas-demo Orders and Warehouse request in this form and
check that today's resources can be generated from it.

## Prior art

[SpecMesh](https://specmesh.github.io/specmesh-build) turns AsyncAPI 2.x into
topics, prefixed ACLs and schemas. Castle studied it and provisions straight from
AsyncAPI 3 instead; see [ADR 0012](../adr/0012-provision-from-asyncapi-3.md) and
[Related work](../related-work.md).
