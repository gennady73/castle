# Generate: from a model to platform resources

`castle generate` turns a model into the resources a platform applies. It only writes files; it
never reads or changes a cluster. See [ADR 0010](../adr/0010-generators.md) and
[ADR 0012](../adr/0012-provision-from-asyncapi-3.md).

It runs the request check first and refuses a model that fails it (exit code 1).

## Targets

| Target | Writes | Status |
|---|---|---|
| `strimzi` | `KafkaTopic` and `KafkaUser` custom resources | Available |
| `registry` | A `ConfigMap` with schemas and a `Job` that registers them in a Confluent-compatible schema registry | Available (ADR 0012) |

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
      # quotas: { environments: [test, prod], headroom: 1.5 }   # off unless set; true = every environment
```

### Quotas

With `quotas` set, each `KafkaUser` gets `spec.quotas` from the rates the model declares:
`producerByteRate` is the sum over the principal's `send` operations, and `consumerByteRate` the
sum over its `receive` operations, of messagesPerSecond x avgMessageBytes x peakFactor (default 1),
times `headroom` (default 1.5, at least 1). Strimzi enforces a quota by throttling the client, so a
side with any operation missing those rates gets no quota, and the generated file says which
operation. Turn quotas on in test first and watch for throttling before prod.

## Example

```
castle generate warehouse-service.asyncapi.yaml --profile profile.yaml \
    --catalog catalog.json --target strimzi --out gitops/prod
```

The output for the example models is committed under
[examples/orders-warehouse/generated/strimzi](../../examples/orders-warehouse/generated/strimzi)
and doubles as the golden files for the tests. The files validate against the Strimzi `v1`
CRD schemas.

## Schema registry mapping

The `registry` target registers the value schema of every topic the service writes and owns,
under the subject `<topic>-value` (the topic name strategy), through the Confluent-compatible
API. Confluent Schema Registry serves it at its root, Apicurio under `/apis/ccompat/v7`.

| Model | Registered as |
|---|---|
| `payload.schema.$ref: ./x.avsc` (or `schemaFormat` with `avro`) | `AVRO`, the file's content |
| `payload.schema.$ref: ./x.proto` (or `schemaFormat` with `protobuf`) | `PROTOBUF` |
| an inline payload, or `$ref: '#/components/...'` | `JSON` (the AsyncAPI schema as JSON Schema) |
| a schema referenced by URL | skipped: it is already in a registry |

It writes two files per service under `schemas/`:

- `castle-schemas-<service>.yaml`: a `ConfigMap` with one request body per subject.
- `castle-register-<service>.yaml`: a `Job` that posts each body with `curl`. Its name carries a
  hash of the schemas, so a schema change gives a new Job. Under Argo CD it is a Sync hook,
  recreated on each sync, and the ConfigMap comes first (sync wave -1).

The registry enforces its compatibility rule. An incompatible change fails the Job with the
registry's message, and under Argo CD the sync fails, so nothing half-applied goes unnoticed.
A refusal (HTTP 4xx, such as 409) fails the Job at once through its pod failure policy; an
unreachable registry, 408, 429 or 5xx is retried twice. Tested against Apicurio Registry 3.4 on
OpenShift: registration, a no-op repeat, 409 on an incompatible Avro change, version 2 on a
compatible one, all under the `restricted-v2` SCC.
Registering the same schema again changes nothing. A channel with more than one message payload
is refused, because one subject holds one schema; give each message type its own topic. When the
profile sets `generators.registry.url`, `castle check` reports this too, along with a schema file it
can't read, even without a reachable registry.

```yaml
profile:
  generators:
    registry:
      url: http://schema-registry.kafka.svc:8080/apis/ccompat/v7   # required
      namespace: kafka
      # image: registry.access.redhat.com/ubi9/ubi-minimal:latest  # needs sh and curl
      # authSecret: registry-credentials                           # keys username, password
      # runAsUser: 65532                                           # plain Kubernetes only, see "Pod security" below
      # argocdHook: false                                          # plain Job, without Argo CD annotations
```

### Pod security

The Job is written to pass the strictest built-in pod rules: no privilege escalation, all
capabilities dropped, the `RuntimeDefault` seccomp profile, the schemas mounted read-only and
`/tmp` as its only writable path. Whether it also needs a user ID depends on the cluster:

| Cluster | `runAsUser` | Why |
|---|---|---|
| OpenShift (`restricted-v2` SCC) | leave it out | The SCC assigns a UID from the namespace's range. A fixed UID outside that range makes the pod fail admission. |
| Kubernetes with Pod Security `restricted` | set it, for example `65532` | The default UBI image runs as root, and `restricted` requires `runAsNonRoot`. Setting `runAsUser` adds `runAsNonRoot: true` and the UID to the container. |
| Kubernetes with `baseline` or no Pod Security | optional | |

`runAsUser` must be a positive number; anything else fails `castle generate`. With your own
`image`, use a UID that image can run as: the script needs only `sh`, `curl` and write access
to `/tmp`.

### Job exit codes

| Exit code | Meaning | What the Job does |
|---|---|---|
| 0 | Every subject registered, or already registered | Completes |
| 3 | The registry refused a schema (HTTP 4xx other than 408 and 429, such as 409 for an incompatible change) | Fails at once through its `podFailurePolicy`, without retries |
| 1 | The registry was unreachable or answered 408, 429 or 5xx | Retried, up to two more pods (`backoffLimit: 2`) |

The script writes everything to stdout, so `oc logs job/<name>` (or `kubectl logs`) shows the
subject, curl's error and the registry's reason in order.

The output for the example models is committed under
[examples/orders-warehouse/generated/registry](../../examples/orders-warehouse/generated/registry).

## Where the files go

The merge request carries them ([ADR 0013](../adr/0013-generated-resources-in-the-merge-request.md)).
Generate each target into the GitOps directory and commit the files with the model change:

```
castle generate warehouse-service.asyncapi.yaml --profile profile.yaml --catalog catalog.json \
    --target strimzi --out gitops/prod/strimzi
```

CI runs the same command with `--check`, which writes nothing and exits 1 when a committed file is
missing or different, showing the first changed line and the command that fixes it.
