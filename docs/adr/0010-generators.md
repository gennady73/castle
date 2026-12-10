# 0010. Generators: Castle's own Strimzi generator first, SpecMesh export as a later phase

Status: Accepted, 2026-12-09

## Context

A merged model has to become platform resources: topics, users with ACLs, and schema
registrations. Two ways were on the table (open question 3): use SpecMesh as a library, or write
Castle's own generators. SpecMesh brings an ecosystem and a provisioner, but reads AsyncAPI 2.x,
has its own naming rules and runs against the cluster. Castle's model is AsyncAPI 3.0 and its
output target is Git, which ADR 0009 makes the source of truth.

## Decision

1. **Phase A: Castle's own generator for Strimzi.** `castle generate` turns a model into
   `KafkaTopic` and `KafkaUser` (ACL) custom resources. The topic resources carry the
   `castle.io/owner` and `castle.io/classification` labels that `castle catalog build` reads, so
   the generate, commit, catalog loop closes inside Castle.
2. **Phase B, later and separate: a SpecMesh export.** The same generator interface gets a
   second target that writes a SpecMesh app spec (AsyncAPI 2.x with SpecMesh conventions) for
   sites that already provision with SpecMesh. Castle does not depend on SpecMesh in phase A.
3. **Design for both now.** Generators sit behind one interface: a checked model in, a set of
   named files out, no cluster access. Targets are chosen by name (`--target strimzi`, later
   `--target specmesh`). Target-specific settings, such as the Strimzi cluster label or
   namespace, come from the profile, not from the model.

## Consequences

- No SpecMesh dependency, license or release cadence in the core build.
- Castle owns the mapping rules for Strimzi, including naming and defaults; they are tested with
  golden files.
- The SpecMesh export needs a 3.0 to 2.x conversion of the parts SpecMesh reads. That work is
  scoped when phase B starts; it does not change Castle's model.
- Where generated files go (CI commits them after merge, or the merge request includes them)
  stays open question 5. The generator only writes files.

## Update, 2026-12-10

Phase B (the SpecMesh export) is dropped. See [ADR 0012](0012-provision-from-asyncapi-3.md).
