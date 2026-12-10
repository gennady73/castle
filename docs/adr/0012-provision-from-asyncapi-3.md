# 0012. Provision straight from AsyncAPI 3.0; no SpecMesh export, no TypeScript rewrite

Status: Accepted, 2026-12-10. Closes open questions 1 (SpecMesh fit) and 2 (AsyncAPI version).
Replaces phase B (the SpecMesh export) of ADR 0010.

## Context

ADR 0010 built Castle's own Strimzi generator and left a SpecMesh export for later. Looking at
that export more closely, SpecMesh reads AsyncAPI 2.x with its own conventions, so the export
would lose information: channels shared between services are split per app, the publish and
subscribe flip of 2.x risks wrong ACLs, and request/reply is flattened. Three ways forward were
compared:

1. **Castle's generator** (built). Reads the 3.0 model directly, writes `KafkaTopic` and
   `KafkaUser` with ACLs, applied by Argo CD. Proven on the OpenShift sandbox: resources Ready,
   all six ACL cases passed.
2. **A SpecMesh fork with a 3.0 adapter** ("Path B"). The adapter maps 3.0 into SpecMesh's
   2.x-shaped domain model. Cross-team reads still have no place (SpecMesh grants access from the
   owner's spec with `grant-access` tags; Castle's consumer declares `receive` and the owner
   approves), topic names must follow SpecMesh's `id` plus `_public`/`_protected`/`_private`
   scheme, and SpecMesh provisions through the admin API rather than GitOps. The guide's own
   estimate is 1 to 2 weeks, plus keeping a fork in step with upstream.
3. **A TypeScript rewrite** on `@asyncapi/parser` with a JS admin client. About 5,000 lines and
   83 tests to port, 3 to 5 weeks. kafkajs has had no release since February 2023; Confluent's
   client needs a native library in air-gapped images; the model hash must match byte for byte or
   recorded approvals stop matching; Node joins the runtime. It gains the official parser and
   ecosystem, which Castle can use without a rewrite.

Two concerns were raised about option 1: Castle's format is not known in the industry, and a
custom parser needs maintenance.

## Decision

1. **Castle keeps its own generator and drops the SpecMesh export.** Generated resources go
   through Git and Argo CD. No admin-API provisioning from merge request CI.
2. **AsyncAPI 3.x is the model format** (3.0 and 3.1). Castle fields stay `x-castle-*`
   extensions, used only for governance facts AsyncAPI has no field for. Topic settings move to
   the standard Kafka channel binding: `bindings.kafka.partitions`, `.replicas` and
   `.topicConfiguration`. `x-castle-overrides` is still read and wins for the same key, for
   compatibility.
3. **Standards back the custom reader instead of replacing it.**
   - The integrations run the official AsyncAPI CLI (`asyncapi validate`) next to the check, so
     the official parser decides whether a file is valid AsyncAPI.
   - A test reads every example published in the AsyncAPI spec repository, so spec drift shows up
     as a failing test.
   - The reader stays custom because it keeps line numbers for every finding and reads
     half-written models. jasyncapi (still 1.0.0-EAP) can replace its internals later without
     changing anything users see.
4. **Taken from SpecMesh:** schema registration. Castle will add a generator step that registers
   each message's schema, applied through GitOps like the rest: `castle generate --target registry`.
5. **Clusters without Strimzi** get a second target later that uses the Java Kafka Admin API,
   run by a controlled job, only when such a cluster needs it.

## Consequences

- No SpecMesh, Node or native library in Castle's build or runtime.
- A model is a plain AsyncAPI 3 document that any AsyncAPI tool opens; only governance metadata
  is Castle's. The CLI validation step needs Node or an image with the CLI in the merge request
  pipeline; air-gapped sites point it at an internal image.
- The AsyncAPI CLI 6.3.1 hides errors when `--suppressAllWarnings` is given, so the integrations
  don't pass it.
- Sites that already provision with SpecMesh are not served by an export; they can still read
  Castle's models as AsyncAPI 3.
