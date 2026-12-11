# Phase 1 scenario: Warehouse subscribes to Orders events in production

Phase 1 has the core only: CLI, CI check and approval evaluation. No web editor, no trial run,
no server. Runnable files are in [examples/orders-warehouse](../../examples/orders-warehouse).
People in the example are invented.

## Setup, done once by the platform team

- `profile.yaml`: default level 1; `environment=prod` raises to 3; `classification=sensitive`
  to 4; limits of 24 partitions, 30 days and 100 GiB retention, 1 MiB messages, at most and at least
  3 replicas; data owner = the topic's owner
  team; security = `security-reviewers`.
- `catalog.json`: teams with prefixes and members, existing topics with owners. A scheduled
  job will refresh it (source still open).
- CI: one required job running `castle check` on a trusted runner.

## Steps

1. **Developer writes the model.** Wen (team-warehouse) adds `warehouse-service.asyncapi.yaml`:
   a `receive` operation on `orders.order-created.v1` and a new topic
   `warehouse.stock-reserved.v1`. The JSON Schema gives field-name completion in the IDE.

2. **Local check.** A first draft without an owner or purpose fails:

   ```
   FAIL  level 3  (profile default: 1; raised by environment=prod: 3)
   x owner-exists         ownership   FAIL
       warehouse-service.asyncapi.yaml:3:1: x-castle-owner is missing: name the team that owns this service
   ```

   With the owner and purpose added:

   ```
   NEEDS_APPROVAL  level 3  (profile default: 1; raised by environment=prod: 3)
   + model-valid  + capacity-limits  + replication-floor  + throughput-budget  + owner-exists
   + topic-naming  + principal-declared  + group-naming  + request-recorded  + purpose-and-schema
   + schema-compatible  + least-privilege-acls
   o owner-approves-access    access-control         NEEDS_APPROVAL
   Required approvals:
     o team-orders (owner-approves-access): team-warehouse wants to read 'orders.order-created.v1', owned by team-orders
   ```

3. **Merge request.** CI runs the same check, stores `verdict.json` (level 3, required approval
   from team-orders, model hash) and posts the decisions-view diagram with the new consumer
   marked. The status is pending, not failed (exit code 3).

4. **Separation of duties.** Will, Wen's teammate, approves. `castle approvals` still says
   `WAITING`: Will is not in team-orders. Wen's own approval never counts.

5. **Data owner approves.** Olivia (team-orders) approves. `castle approvals` says `MERGEABLE`.

6. **Merge and deploy.** Generators and the existing GitOps flow take over (generators are not
   built yet: they wait on the SpecMesh decision).

## Variations covered by the same flow

| Change | Result |
|---|---|
| `x-castle-environment: dev` | Level 1, PASS, no approvals: one person goes from model to merge |
| `x-castle-classification: sensitive` | Level 4; `security-reviewers` added; at least one independent approval required |
| `partitions: 48` on the new topic | `capacity-limits` FAIL at that line; nothing reaches a human |
| New topic named outside `warehouse.`, or not `<name>.v<version>` | `topic-naming` FAIL |
| `replicas: 2`, or `min.insync.replicas` equal to `replicas` | `replication-floor` FAIL |
| 2,000 messages/s of 1 KiB at peak factor 3 on one topic | `throughput-budget` FAIL: 5.9 MiB/s is over the 5 MiB/s budget |
| A required Avro field added without a default | `schema-compatible` FAIL with the registry's reason (when the profile names a registry) |
| An operation without `x-castle-access.principal` | `principal-declared` FAIL |
| Consumer group `billing-reader` for principal `warehouse-service` | `group-naming` FAIL: the profile template is `{principal}` or `{principal}.{name}` |
| Consumer group `warehouse-service.*`, or a `{param}` in a topic address | `least-privilege-acls` FAIL (level 3 and up) |
| Model changed after approval | Model hash changes; approvals for the old hash are BLOCKED as stale |

## Done when

This scenario runs end to end on GitHub and on GitLab Free. Today it runs from the CLI and in
this repository's own CI; the forge adapters are not built yet.
