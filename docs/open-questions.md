# Open questions

Updated 2026-12-10. Decisions already taken are in [adr/](adr/).

## Blocking phase 1 completion

1. **SpecMesh fit.** Decided in ADR 0012: no spike and no SpecMesh export; Castle provisions
   straight from AsyncAPI 3 and adds schema registration itself.
2. **AsyncAPI version.** Decided in ADR 0012: AsyncAPI 3.x, with topic settings in the standard
   Kafka binding.
3. **Model to resources.** Decided in ADR 0010: Castle's own Strimzi generator (built,
   `castle generate`), a SpecMesh export as a later phase.
4. **Control catalogue for levels 0 to 3.** Done, in two phases. Phase A adds
   checks that read only the model and profile: `replication-floor`, `principal-declared`,
   `group-naming` and `topic-naming` (naming templates in the profile, see
   [naming](concepts/naming.md)),
   `least-privilege-acls`, and byte limits in `capacity-limits`. Phase B adds
   `throughput-budget` (per topic) and `schema-compatible` (the registry's own rule). Later: a
   per-team throughput budget, which needs rates in the catalog.
5. **Where generated output goes.** Decided in ADR 0013: the merge request carries it, and CI
   checks it is current with `castle generate --check`.
6. **GitLab Free approval gate.** Decided in ADR 0011: the gate job reads approvals through the
   API, and a scheduled sweep retries it once they are enough.
7. **Test bed.** kaas-demo is read-only; a fork or sandbox repository is needed on GitHub
   and GitLab.

## Small confirmations

- `x-castle` as the extension prefix (used by the code).
- Mermaid diagrams in the MR in phase 1 (implemented).
- Maven and JDK 21 (provisional, ADR 0006); jlink or GraalVM native image for distribution.
- Java package `io.github.gennady73.castle` (provisional).
- Name collision check for Castle and Metamorph.
- Definition of done: the phase 1 scenario runs end to end on GitHub and GitLab Free.

Decided since the first version of this list: the license is Apache 2.0 (ADR 0007); the
catalog source and team identity (ADR 0009); generators (ADR 0010); GitLab Free approval gate (ADR 0011); SpecMesh and the AsyncAPI version (ADR 0012); generated output in the merge request (ADR 0013); the trial-run harness and tier (ADR 0017, proposed).

## Can wait

- Trial tier location per site beyond OpenShift (ADR 0017 covers one namespace per trial on OpenShift).
- Trial runs for Kafka Connect participants.
- Evidence store product (ADR 0005 fixes the approach).
- SVG renderer and the KSTD-like look.
- Kafka Connect.
- Editor targets beyond Monaco.
