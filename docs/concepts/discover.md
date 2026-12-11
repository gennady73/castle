# Discover: a draft model from a running cluster

`castle discover` helps a team that already runs a service in dev or staging and now wants to
take it to production. It reads what the cluster shows about the service and writes a draft
AsyncAPI model. The team completes the draft and submits it as a normal request. See
[ADR 0009](../adr/0009-catalog-source.md), point 3.

The draft only proposes. It never feeds the catalog, and it is checked at the target level like
any other request.

## What it reads

| From | What | Becomes |
|---|---|---|
| Kafka Admin API: ACLs for the principal | `READ` on a topic | a `receive` operation |
| | `WRITE` on a topic | a `send` operation |
| | `ALL` on a topic | both |
| Kafka Admin API: topics | partitions, replicas, topic settings that differ from the broker default (for example `retention.ms`) | `bindings.kafka` on topics the service writes |
| Schema registry `/subjects` | a `<topic>-value` subject | the message payload, referencing the registry's latest schema |
| Command line | `--produces`, `--consumes` | operations, for clusters without an authorizer |

Prefixed and wildcard ACLs are expanded to the topics that exist, with a warning, because they
often grant more than the service uses. DENY ACLs are ignored with a warning.

## What it leaves for people

The cluster cannot know these, so the draft leaves them as `# TODO` comments and the check fails
until someone fills them in:

- `x-castle-owner`: the owning team;
- `x-castle-purpose` and `x-castle-classification` on every topic the service writes;
- the payload of a message with no registry subject;
- `x-castle-rates`.

## Production is refused

`--environment prod` (also `production`, `prd`, `live`) stops with exit code 2. Production is
described by Git, not by a live cluster. The Admin client only lists and describes; it never
changes the cluster.

## Example

```
castle discover --bootstrap staging-kafka:9092 --command-config staging-admin.properties \
    --environment staging --principal User:warehouse-service \
    --registry https://registry.staging.example/apis/ccompat/v7 \
    --out warehouse-service.asyncapi.yaml
castle check warehouse-service.asyncapi.yaml --profile profile.yaml --catalog catalog.json
```

`--command-config` takes the usual Kafka admin client properties (`security.protocol`,
`sasl.mechanism`, `sasl.jaas.config`, `ssl.*`). `--target-environment` sets
`x-castle-environment` in the draft and defaults to `prod`.

Abridged output for a service that reads `orders.order-created.v1` and writes under the
`warehouse.` prefix:

```yaml
asyncapi: 3.0.0
info:
  title: warehouse-service
  version: 0.1.0
  # TODO x-castle-owner: the team that owns this service
  x-castle-environment: prod
channels:
  warehouseStockReservedV1:
    address: warehouse.stock-reserved.v1
    # TODO x-castle-purpose: what one event on this topic means
    # TODO x-castle-classification: public, internal, sensitive or secret
    bindings:
      kafka:
        partitions: 6
        replicas: 3
        topicConfiguration:
          retention.ms: 604800000
    messages:
      warehouseStockReservedV1:
        payload:
          schemaFormat: application/schema+json;version=draft-07
          schema:
            $ref: https://registry.staging.example/apis/ccompat/v7/subjects/warehouse.stock-reserved.v1-value/versions/latest/schema
operations:
  publishWarehouseStockReservedV1:
    action: send
    channel:
      $ref: '#/channels/warehouseStockReservedV1'
    # TODO x-castle-rates: { messagesPerSecond: ..., avgMessageBytes: ..., peakFactor: ... }
    x-castle-access:
      principal: warehouse-service
```
