# Architecture

Status: phase 1 in progress. Decisions are recorded as [ADRs](adr/).

## One core, many hosts

The request check is a pure function:

```
check(model, profile, catalog snapshot) -> verdict
```

It reads no files and makes no network calls. Every surface calls the same library, which is
what keeps "clean in the editor" equal to "clean in CI".

```
                 +--------------------- castle-core (pure Java) ----------------------+
                 |  model      policy           approval        complete    diagram   |
 model.yaml ---> |  reader  -> level + controls -> evaluator     values      Mermaid   |
 profile.yaml -> |           (control catalogue)                                      |
 catalog.json -> |                                                                    |
                 +---------------------------------^-----------------------------------+
                                                   |
        +-------------------+----------------------+---------------------+
        |                   |                      |                     |
   castle-cli          CI job (phase 1)      HTTP API (phase 2)    language server
   check, approvals,   runs castle-cli       /check /complete      (later, optional,
   diagram, complete,  on a trusted runner   /diagram for the      for VS Code and
   hash                                      Monaco web editor     IntelliJ)
```

## Modules

| Module | Contents | Depends on |
|---|---|---|
| `castle-core` | Model loading with source ranges, AsyncAPI reader, model hash, control catalogue, profile, policy engine, approval evaluator, value completion, Mermaid renderer, topology model with pluggable renderers (ADR 0015) | SnakeYAML Engine, Jackson |
| `castle-catalog` | `CatalogSource` interface and sources: Strimzi topics in Git, `teams.yaml`, GitLab groups, GitHub teams, schema registry, break-glass overrides. Does network and file I/O | castle-core |
| `castle-discover` | `ClusterView` over the Kafka Admin API, `RegistryView` over the registry's REST API, and the draft model generator for `castle discover` (ADR 0009). Read-only towards the cluster | castle-core, kafka-clients |
| `castle-generate` | `Generator` interface, the Strimzi target (`KafkaTopic`, `KafkaUser`, ADR 0010) and the schema registry target (ADR 0012). Writes files only | castle-core, SnakeYAML Engine |
| `castle-trial` | The trial-run harness (ADR 0017): runs a `TrialPlan` against the trial tier with the Kafka Java client and returns `Measurements`. Synthetic data only | castle-core, kafka-clients |
| `castle-forge` | Forge adapters. GitLab: REST v4 client, approval gate, note upsert, scheduled sweep (ADR 0011). GitHub: REST client, approval gate on reviews, comment upsert | castle-core |
| `castle-cli` | `castle check`, `approvals`, `diagram`, `topology`, `complete`, `hash`, `catalog build`, `discover`, `generate`, `gitlab gate`, `gitlab note`, `gitlab sweep`, `github gate`, `github note`, `trial plan`, `trial run`, `trial evidence`. All file I/O for the core lives here | castle-core, castle-catalog, castle-discover, castle-generate, castle-trial, castle-forge, picocli |

Planned, not started: `castle serve` (a thin HTTP wrapper for the web editor spike).

## Core API

`io.github.gennady73.castle.Castle` is the whole public surface:

| Function | Returns | Used by |
|---|---|---|
| `check(name, modelText, profile, catalog)` | `Verdict`: outcome, level and reasons, control results with findings and source ranges, required approvals, model hash | CLI, CI, editor markers |
| `approvals(verdict, approvals, catalog)` | `ApprovalResult`: MERGEABLE, WAITING or BLOCKED, per requirement who satisfied it | Forge adapters |
| `complete(modelText, line, column, profile, catalog)` | Completion items | Editor |
| `diagram(modelText, baseText, view, catalog)` | Mermaid text, with additions and removals marked when a base is given | MR comment, editor preview |
| `trialPlan(modelText, profile)` | `TrialPlan`: producers at rate x peak factor, consumers, thresholds, negative tests | `castle trial plan` |
| `evidence(plan, measurements)` | `Evidence`: pass or fail per check, tied to the model hash | `castle trial evidence` |
| `approvals(verdict, approvals, catalog, evidence)` | As `approvals`, and waits for passing trial evidence when the verdict has `trial-run` | Forge adapters |
| `hash(modelText)` | `sha256:` of the canonical model | Evidence, stale-approval detection |

## Data flow in phase 1

```
developer edits model (IDE: field completion from schema/castle-model.schema.json)
  -> castle check (local)                     same code as CI
  -> merge request
  -> CI: castle check --out verdict.json      required status; exit 0 PASS, 3 NEEDS_APPROVAL, 1 FAIL
  -> CI: castle diagram --base main --markdown   posted to the MR
  -> approvals given on the MR
  -> adapter: castle approvals                requester never counts; stale if model hash changed
  -> merge
  -> (generators, then the existing GitOps pipeline)
```

## Key rules in the code

- **Level** = max(profile default, level requested in the model, every `raise_if` rule that matches). A model can raise its level but never lower it.
- **Owned vs referenced topics.** A channel whose address is an existing catalog topic of another team is a reference. Capacity, naming, purpose and classification controls apply only to topics the model owns. Referencing another team's topic triggers `owner-approves-access` from level 3.
- **Removing a topic others read needs them.** When the caller passes the base model and the other services' models (`castle check --base --readers`), a topic the model no longer writes but another service still reads triggers `readers-approve-removal` at every level: one approval from each reading team. A reading team that can't approve (no owner, missing from the catalog, no members) is handed to the profile's `human:platform` role. Approvals name teams, never people, and the gate reads team members from the catalog when it runs, so someone who moved teams or left stops counting once the team list is updated.
- **Partitions only go up, and readers agree.** For a topic that exists, the current count is the higher of the catalog's and the base model's. `partitions-not-reduced` fails a lower count at every level, because Kafka can't reduce partitions. This includes a model that stops stating a count when `generators.strimzi.defaults.partitions` is lower. A higher count moves keys to other partitions and breaks their order: it leaves a notice, and from level 3 `readers-approve-partitions` asks each reading team, found the same way as for a removal.
- **Classification follows the data.** From level 4, `classification-not-lowered` asks security when a model lowers an existing topic's classification, or writes to a topic classified lower than one it reads (a dead-letter topic, for example, holds copies of the original messages). For a topic it reads, the more sensitive of the catalog's and the model's classification counts. The order is that of the profile's `classifications`, least sensitive first.
- **Requester never counts** as an approver, at any level. From level 4, `not-self-approved` also requires at least one independent approval.
- **Approvals are tied to the model hash.** If the model changes, earlier approvals are stale.
- **Findings carry source ranges.** Objects point at their key line, scalars at their value. Editors can show them as markers without extra work.

## Formats

Field-level reference and JSON Schemas for each format: [reference](reference/README.md).

| File | Format | Status |
|---|---|---|
| Model | AsyncAPI 3.0 + `x-castle-*` | AsyncAPI version is provisional (open question 2) |
| Profile | YAML, see `examples/orders-warehouse/profile.yaml`. The shorthand `raise_if: { env=prod: 3 }` from the design docs is accepted too | Provisional |
| Catalog snapshot | JSON: environment, teams (id, prefixes, members), topics (name, owner, partitions, classification), subjects, warnings, break-glass entries. Built by `castle catalog build` | ADR 0009 |
| Approvals | JSON: requester, approvers, optional model hash | What a forge adapter will produce |
| Verdict | JSON, the serialized `Verdict` record | Stable within 0.x only |
| Control catalogue | `castle-core/src/main/resources/castle/controls.yaml` | Illustrative: open question 4 |
