# Generate: from a model to platform resources

`castle generate` turns a model into the resources a platform applies. It only writes files; it
never reads or changes a cluster. See [ADR 0010](../adr/0010-generators.md).

It runs the request check first and refuses a model that fails it (exit code 1).

## Targets

| Target | Writes | Status |
|---|---|---|
| `strimzi` | `KafkaTopic` and `KafkaUser` custom resources | Available |
| schema registration | One registration per message schema, applied by GitOps | Next (ADR 0012) |

Every target implements the same `Generator` interface: a checked model in, named files out.

## Strimzi mapping

| Model | Resource |
|---|---|
| A channel the service sends to | `KafkaTopic`, unless the catalog says another team owns the topic |
| `bindings.kafka.partitions`, `.replicas` | `spec.partitions`, `spec.replicas` (profile defaults when missing) |
| `bindings.kafka.topicConfiguration`, such as `retention.ms` | `spec.config` (a `cleanup.policy` list becomes `delete,compact`) |
| `x-castle-overrides` (compatibility) | the same places; wins over `bindings.kafka` for the same key |
| `info.x-castle-owner`, `x-castle-classification` | labels `castle.io/owner`, `castle.io/classification`, which `castle catalog build` reads back |
| A `send` operation | ACL `Write`, `Describe` on the topic |
| A `receive` operation | ACL `Read`, `Describe` on the topic, and `Read` on the consumer group |
| `x-castle-access.principal` | one `KafkaUser` per principal |
| `x-castle-access.group` | the consumer group; defaults to the principal |

A topic name that is not a valid Kubernetes name (for example `Orders_Created`) gets a cleaned
resource name and keeps its real name in `spec.topicName`.

## Settings

In the profile, under `generators.strimzi`:

```yaml
profile:
  generators:
    strimzi:
      cluster: my-cluster          # required: the strimzi.io/cluster label
      namespace: kafka             # optional
      apiVersion: kafka.strimzi.io/v1   # default; use kafka.strimzi.io/v1beta2 before Strimzi 0.49
      authentication: tls          # tls, scram-sha-512, tls-external, or none
      defaults: { partitions: 3, replicas: 3 }
      # ownerLabel: castle.io/owner
      # classificationLabel: castle.io/classification
```

## Example

```
castle generate warehouse-service.asyncapi.yaml --profile profile.yaml \
    --catalog catalog.json --target strimzi --out gitops/prod
```

The output for the example models is committed under
[examples/orders-warehouse/generated/strimzi](../../examples/orders-warehouse/generated/strimzi)
and doubles as the golden files for the tests. The files validate against the Strimzi `v1`
CRD schemas.

Where the files go, committed by CI after the merge or included in the merge request, is still
[open question 5](../open-questions.md).
