# Kafka Connect (phase 2)

Castle starts with producers and consumers. Kafka Connect comes in phase 2,
once that path works end to end.

## Connectors as participants

- A **source** connector acts as a producer, with an external system as its origin.
- A **sink** connector acts as a consumer, with an external system as its destination.

AsyncAPI has no connector concept, so the model needs an `x-castle-connector`
extension: connector class, plugin version, external endpoint, and the topics
it reads or writes.

In the diagram, KSTD's "External System" and "External DB" components are a
natural notation for the external end.

## Governance issues plain clients don't have

### Identity

On a shared Connect cluster, connectors run as the worker's principal by
default, so ACLs can't separate tenants. Recommended: one Connect cluster per
tenant or domain. The alternative is a tightly restricted
`connector.client.config.override.policy`.

### Data leaving the platform

A sink connector sends data out. That is data egress and needs the data owner's
sign-off, so a sink connector is at least level 3 regardless of the profile's
default.

### Supply chain

Connector plugins are JAR files. They are baked into a reviewed image (for
example Strimzi's KafkaConnect build, or a prebuilt image) and connectors are
managed as `KafkaConnector` resources in Git. On air-gapped sites this is the
only way plugins arrive.

### Evaluation

Without the external system, only the configuration can be checked. Connect's
REST endpoint `PUT /connector-plugins/{plugin}/config/validate` can be part of
the request check. A full trial run needs a stand-in for the external system.
