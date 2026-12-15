# 0017. Trial run: Java harness, a throwaway namespace with its own Kafka, opt-in gate

Status: Proposed, 2026-12-15 (load tool pending the maintainer's choice)

## Context

Phase 3 is "evidence before approval": a trial run on synthetic data, with evidence tied to the
model hash, that approvers decide from ([trial run and approval](../concepts/trial-run-and-approval.md)).
Three choices were open: the load tool, where the trial tier lives, and how the gate reads evidence.

## Decision

- **Load tool: a small Java harness in Castle** (`castle-trial`, on `kafka-clients`, which
  `castle-discover` already uses). One jar and one image for air-gapped sites. Negative tests see
  the client's real `TopicAuthorizationException` and `GroupAuthorizationException`. xk6-kafka stays
  the tool for capacity tests beyond the design's own rates (for example the separate
  kafka-load-test framework); Castle does not ship it.
- **Plan and evaluation are pure, in `castle-core`.** `TrialPlanner` derives load, thresholds and
  negative tests from the model and the profile; `TrialEvaluator` turns the harness's
  `Measurements` into `Evidence` with pass or fail per check. A check without a measurement fails.
  Only the harness does I/O.
- **Trial tier on OpenShift: one namespace per trial, with its own three-broker ephemeral Strimzi
  Kafka**, a quota, no PVCs, an egress policy that keeps the harness inside the namespace, and a
  `castle.io/expires` annotation that a reaper CronJob honours if the pipeline dies. The generated
  `KafkaTopic` and `KafkaUser` resources are applied there with SCRAM, so the ACLs under test are
  the ones the merge request would deploy. Shared clusters such as `kaas-dev` are not used.
- **Gate: control `trial-run`, level 3, at approval time, on when the profile sets
  `trial.required: true`.** Off by default while phase 3 rolls out. When on, approvals wait for
  passing evidence for the same model hash; evidence for another hash is stale. Evidence that is
  given always counts: a failed trial for this model blocks the merge at any level.
- **Storage at levels 0 to 3** stays as ADR 0005 says: `evidence.json` as a CI artifact, its
  summary in the merge request note. Levels 4 and 5 (S3 with Object Lock, signed manifest) are a
  later slice.

## Consequences

- A trial needs a cluster where CI may create namespaces and an operator that watches them.
- The plan is part of the evidence (`planHash`), so a reviewer can see which thresholds applied.
- A trial proves the design is consistent, the ACLs refuse what they should, and the declared
  load fits the partitions. It does not prove production capacity.
