# Writing the model

## Contents

- Read another team's topic
- Publish a new topic
- Rules that are easy to miss
- Start from a running service

## Read another team's topic

Find the exact topic name and its owner in the catalog. Add a channel with only the address and the
message, and a `receive` operation. Purpose, classification, partitions and retention belong to the
owner's model, so leave them out.

```yaml
channels:
  orderCreated:
    address: orders.order-created.v1
    messages:
      orderCreated:
        payload:
          schemaFormat: application/vnd.apache.avro;version=1.9.0
          schema:
            $ref: ./schemas/order-created-v1.avsc
operations:
  consumeOrderCreated:
    action: receive
    channel:
      $ref: '#/channels/orderCreated'
    x-castle-rates:
      messagesPerSecond: 200
    x-castle-access:
      principal: warehouse-service
      group: warehouse-service        # optional; defaults to the principal
```

Take the schema from the owner's model or the registry; don't write your own version of it. From
level 3 the owning team must approve, so tell the person which team that is.

## Publish a new topic

Search the catalog first: an existing topic may already carry this data.

```yaml
info:
  title: warehouse-service
  version: 1.0.0
  x-castle-owner: team-warehouse            # a team id from the catalog
  x-castle-environment: prod                # can raise the level
channels:
  stockReserved:
    address: warehouse.stock-reserved.v1    # must match the profile's naming.topic
    x-castle-purpose: One event per order whose stock was reserved.
    x-castle-classification: internal       # one of the profile's classifications
    bindings:
      kafka:
        partitions: 6
        topicConfiguration:
          retention.ms: 604800000
    messages:
      stockReserved:
        bindings:
          kafka:
            key: { type: string, description: The orderId. }
        payload:
          type: object
          properties:
            orderId: { type: string }
operations:
  publishStockReserved:
    action: send
    channel:
      $ref: '#/channels/stockReserved'
    x-castle-rates:
      messagesPerSecond: 150
      avgMessageBytes: 256
      peakFactor: 2                         # peak over average; defaults to 1
    x-castle-access:
      principal: warehouse-service
```

Ask the person for what only the team knows: what one event means, how sensitive the data is, the
expected rate and size, how long readers need the data, and which events must stay in order. The
message key decides order: events with the same key go to the same partition.

To see the valid values at a position, such as owner teams or classifications (line and column count
from 1):

```sh
castle complete services/warehouse-service.asyncapi.yaml --line 7 --column 21 --profile platform/profile.yaml --catalog platform/catalog.json
```

## Rules that are easy to miss

- Set partitions, replicas and topic settings in `bindings.kafka`. `x-castle-overrides` exists for
  old models and wins over the binding for the same key; don't add it to new ones.
- One message type per topic when schemas are registered, because a subject holds one schema.
- Partitions can go up but never down, and going up moves keys to other partitions. Suggest enough
  from the start, within the profile's limit.
- An incompatible schema needs a new topic version (`.v2`) next to the old one, not an edit.
- Principals, groups and topics are exact names. No wildcards.
- A rarely used topic can say so with `x-castle-activity: { expectedEvery: P1Y }`, which keeps it off
  the unused-topics report.
- Most setups check one model per merge request. Split a change to two services.

## Start from a running service

When the service already runs in dev or staging, draft the model from its ACLs and topics. This reads
the cluster, so use it only when the person asks and supplies the admin client properties. Don't print
that file: it holds credentials. Production clusters are refused by design.

```sh
castle discover --bootstrap staging-kafka:9092 --command-config staging-admin.properties --environment staging --principal User:warehouse-service --out services/warehouse-service.asyncapi.yaml
```

The draft leaves owner, purpose, classification and rates as `TODO` for the team to fill in.
