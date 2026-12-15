# Castle

Castle is a design-time governance tool for event streaming on Apache Kafka®.
A developer describes the service they need as a model. Castle checks it
against the organization's governance level, shows it as a live diagram,
proves it in a trial run, and hands a reviewed change to the deployment
pipeline.

> Status: phase 1 in progress. The core library and CLI run the request check, approval
> evaluation, value completion and Mermaid diagrams. See [architecture](docs/architecture.md).

## Try it

Needs JDK 21 or newer. The Maven wrapper (`./mvnw`, or `mvnw.cmd` on Windows) downloads Maven 3.9 on first use; an installed Maven 3.9 or newer works too. Maven must run on that JDK: set `JAVA_HOME` if `./mvnw -v` shows an older Java. The build stops with a clear message otherwise.

```sh
./mvnw -q package
cd examples/orders-warehouse
java -jar ../../castle-cli/target/castle.jar check warehouse-service.asyncapi.yaml \
  --profile profile.yaml --catalog catalog.json
```

More commands are in the [example README](examples/orders-warehouse/README.md).

## The problem

Every company provisions Kafka topics, users and access differently. Under the
different forms, they all try to protect the same seven things: ownership,
purpose, access control, shared capacity, compliance, separation of duties and
traceability. Governance breaks when a process checks the form and drops one of
them, most often ownership.

Today the request, the review and the evidence live in different places. The
developer fills in a form or YAML file, an architect reviews it by reading
config, and nobody can say which governance goals the result actually meets.

## The idea

Castle combines two parts:

| Part | Working name | What it does |
|---|---|---|
| Core | **Castle** | Turns the seven governance intents into a 0 to 5 ladder of controls. An organization picks its level with a small profile, and Castle computes which checks and approvals a request needs. |
| Engine | **Metamorph** (suggested) | Model-first design. An AsyncAPI document with Castle extensions is the source of truth. A diagram is generated from it as a live preview, the way a Markdown preview works in an editor. The engine also runs the trial run and generates deployable resources. |

One model serves two roles. A developer writes a simple design. An architect
opens the same model in a more detailed view, corrects it and approves it. At
low governance levels one person can go all the way alone:

```
simple design -> evaluation (trial run) -> solution -> deploy
```

## Documents

- [Vision](docs/vision.md): who Castle is for, what it will and won't do, and the phases.
- [Architecture](docs/architecture.md) and [decision records](docs/adr/).
- [Phase 1 scenario](docs/scenarios/phase-1.md).
- [Running Castle in CI](docs/running-in-ci.md).
- [Castle for Claude Code](claude-plugin/README.md): a plugin that guides people through a request in plain words.
- [Reference](docs/reference/README.md): CLI, configuration files, data formats, CI variables and the JSON Schemas for each.
- Concepts
  - [Governance ladder](docs/concepts/governance-ladder.md): the seven intents, levels 0 to 5, and the algorithm.
  - [Model](docs/concepts/model.md): AsyncAPI plus Castle extensions as the source of truth.
  - [Editor and preview](docs/concepts/editor-and-preview.md): live diagram, three views, code completion, linter and quick fixes.
  - [Trial run and approval](docs/concepts/trial-run-and-approval.md): evidence before approval, then the merge request.
  - [Deployment modes](docs/concepts/deployment-modes.md): air-gapped first, open as a relaxation, GitHub and GitLab.
  - [Catalog](docs/concepts/catalog.md): where teams, topics and subjects come from.
  - [Kafka Connect](docs/concepts/kafka-connect.md): phase 2.
- [Related work](docs/related-work.md): existing tools and how Castle relates to them.
- [Open questions](docs/open-questions.md)

## Origin

Castle grew out of a review of a Kafka-as-a-Service prototype
([kaas-demo](https://github.com/gennady73/kaas-demo)), which uses a request
file, an automated request check and GitOps deployment with Strimzi and Argo CD.
Castle generalizes that request check into a governance core and adds a design
engine in front of it.

## Name

In Franz Kafka's novel *The Castle*, the surveyor K. spends the whole book
trying to get approval from an opaque bureaucracy. Castle aims to make approval
transparent. *Metamorph* refers to *The Metamorphosis*: the model transforms
from a simple design into an evaluated, deployable solution.

## Trademarks

Apache Kafka, Kafka and the Kafka logo are trademarks of the Apache Software
Foundation. Castle is not affiliated with or endorsed by the Apache Software
Foundation. Following the ASF trademark policy, Castle does not use "Kafka" in
its product names and refers to itself as a tool *for* Apache Kafka.

## License

Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
