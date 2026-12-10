# Related work

Castle combines ideas that exist separately. This page maps existing tools onto
Castle's core, engine and views, and says how Castle relates to each.

## Building blocks

| Role | Tool | What it covers | Relation to Castle |
|---|---|---|---|
| Model language | [AsyncAPI](https://www.asyncapi.com/) | Standard contract for channels, messages and Kafka bindings | Castle's model format, extended with `x-castle` |
| Model to Kafka resources | [SpecMesh](https://specmesh.github.io/specmesh-build) | AsyncAPI to topics, prefixed ACLs and schemas, plus chargeback metrics | Closest existing match. Studied; Castle provisions from AsyncAPI 3 itself and adopts its schema registration idea (ADR 0012) |
| Catalog view | [EventCatalog](https://eventcatalog.dev/docs/plugins/asyncapi/intro) | Catalog pages generated from AsyncAPI | Possible consumer of Castle models for discovery (level 2) |
| Contract evaluation | [Microcks](https://microcks.io/) | Kafka mocks and conformance tests from AsyncAPI | Candidate for the trial run's contract tests |
| Load evaluation | [xk6-kafka](https://github.com/mostafa/xk6-kafka) | Kafka load tests with thresholds | Candidate load tool for the trial run |
| Diagram notation | [KSTD](https://kstd.thriving.dev/) | Excalidraw notation for Kafka Streams topologies | Notation and label conventions for the generated preview |
| Multi-view modelling | [Structurizr](https://structurizr.com/) (C4) | One model, many generated views, layout separate from model | Pattern for the three views |
| Developer front end | [Backstage](https://backstage.io/) templates | Form that opens a pull request | A possible front end that writes a Castle model |

## Approval and governance tools

| Tool | Approval model | Gap Castle addresses |
|---|---|---|
| Strimzi operators + Argo CD | None in the operator; approval is the Git merge, plus manual sync or sync windows | No notion of governance level or required approvers |
| JulieOps | PR review plus a CI verification pipeline | Fixed rules, no per-organization ladder |
| Klaw | Built-in: a different user approves; cross-team subscriptions need both teams | Approvals live in its database, outside Git |
| Conduktor | Owning team approves access; resource policies | Commercial control plane; exceptions go to admins |
| Kpow | Staged mutations approved by an admin | UI actions, not reviewed models |
| Confluent Cloud Data Portal, Aiven governance | Owner approves access requests | SaaS only, not usable air-gapped |
| Terraform providers | PR review of the plan, optional OPA or Sentinel | All approval rules left to the organization |

No tool reviewed ships a configurable approval chain driven by governance
intents. Each either hard-codes "owning team approves" or hands approval to the
Git forge. That gap is Castle's core.

## Sources for the problem statement

- Anatoly Zelenin and Alexander Kropp, *Apache Kafka in Action* (Manning, 2025),
  section 14.1.3 "Managing Kafka resources", pages 244 to 245: "the processes
  for resource approval differ from company to company."
- John Santaferraro, *The Top 6 Reasons Kafka Projects Fail*, Risk 5 "Lack of
  Governance", page 7: topics created "without documenting the source of the
  data, the data owners".
