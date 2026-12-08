# Vision

## In one sentence

Castle lets a team design an event-streaming service as a model, see what
governance it needs, prove it works, and ship it, with the organization's own
rules applied the same way every time.

## Who it is for

| Role | What they want | What Castle gives them |
|---|---|---|
| Developer (requester) | Get topics, users and access quickly, without learning the platform's rules first | A simple view, code completion that offers only valid choices, and a check that runs locally before anyone reviews |
| Architect (reviewer) | Turn a rough request into a production-ready design, and approve on evidence rather than on reading config | A decisions view of the same model, quick fixes, and trial-run results tied to the exact model version |
| Platform team | Protect shared capacity and keep one way of provisioning | One request format, one automated check, generated resources, a clear list of approvals per request |
| Data owner, security, auditor | Know who owns the data, who may read it, and who approved what | Ownership and classification as required model fields, separation of duties enforced, signed evidence at higher levels |

The same person may hold several roles. At low governance levels a developer
can go from design to deployment alone. From level 3 up, the organization's
profile requires other people to sign.

## Principles

1. **Intents over forms.** Organizations differ in how they approve, not in what
   they want to protect. Castle models the seven intents and lets each
   organization choose how strictly to enforce them.
2. **A fixed core and a small plug-in.** The control catalogue, the algorithm and
   the request check are the same for everyone. An organization edits only its
   profile and the mapping of roles to people.
3. **The model is the source of truth.** A text model, reviewed as a diff, is what
   gets approved. Diagrams are generated from it and never edited directly.
4. **Defaults are hidden, decisions are shown.** Most of a streaming design
   follows from defaults. Castle stores defaults plus overrides and shows the
   overrides.
5. **Shift left, but trust only CI.** Completion and the linter help in the
   editor. The request check in CI stays the final word, because an editor can't
   enforce anything.
6. **Evidence before approval.** A trial run on synthetic data produces evidence
   that approvers decide from. The evidence is tied to the model's hash.
7. **Air-gapped first.** Everything works offline. Connected sites get a relaxed
   version of the same build.
8. **Generate, don't replace.** Castle produces Git changes for the deployment
   tools an organization already runs (for example Strimzi resources applied by
   Argo CD). It does not become a deployment platform.

## Scope

### In scope

- Producers and consumers: topics, schemas, Kafka users, ACLs, quotas, expected rates.
- Kafka Streams applications at the boundary: their input and output topics,
  plus the internal topics and prefix ACLs implied by `application.id`.
- The governance ladder, the request check, approvals and evidence.
- Trial runs in a dedicated trial tier.
- GitHub and GitLab adapters.

### Out of scope

- Processor-level design inside an application. That is the developer's business.
- Editing the diagram as a canvas. The diagram is a preview.
- Running production traffic before approval. A trial run is not a canary.
- Replacing GitOps tools, operators or the schema registry.
- Hosted SaaS dependencies.

### Later

- Kafka Connect, in phase 2.
- Runtime controls at level 5 (recertification, drift detection) as scheduled jobs.

## Phases

| Phase | Goal | Done when |
|---|---|---|
| 0. Prove the model | Express one real request (the kaas-demo Orders and Warehouse request and its Avro schema) as one AsyncAPI file with Castle extensions | Today's KafkaTopic and KafkaUser files can be generated from it |
| 1. Core | Control catalogue, profile, level computation, request check that reports `level` and `required_approvals` | The check runs in CI and locally, on GitHub and GitLab |
| 2. Editor | JSON Schema for completion, linter in the editor, generated preview with the three views | A developer can write a valid request in VS Code or IntelliJ without reading platform docs |
| 3. Trial run | Trial tier, synthetic data, thresholds from expected rates, evidence tied to the model hash | An approver can approve or reject from the evidence panel |
| 4. Connect and runtime | Kafka Connect participants, level 5 scheduled controls | A sink connector request routes to the data owner, and drift raises a finding |

## What success looks like

- Approvers see fewer bad requests, because completion offered only valid choices.
- Every deployed topic has a real owner and a purpose.
- An organization can answer "which governance level do we actually meet?" from
  a report, not from a workshop.
- Moving an organization up the ladder is a profile change, not a new process.
