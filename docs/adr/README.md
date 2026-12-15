# Architecture decision records

| # | Decision | Status |
|---|---|---|
| [0001](0001-java-core.md) | Java core, TypeScript only for the web front end | Accepted |
| [0002](0002-no-server-in-phase-1.md) | No server in phase 1, Git as the database | Accepted |
| [0003](0003-editor-integration-over-stateless-http.md) | Monaco over stateless HTTP, no LSP in the browser | Proposed, pending a spike |
| [0004](0004-kstd-as-inspiration-only.md) | KSTD as inspiration only | Accepted |
| [0005](0005-evidence-storage-by-level.md) | Evidence storage by level | Accepted |
| [0006](0006-maven-and-jdk-21.md) | Maven and JDK 21 | Provisional |
| [0007](0007-apache-2-license.md) | Apache License 2.0 | Accepted |
| [0008](0008-ci-layout.md) | Castle's own CI vs. Castle in users' CI | Accepted |
| [0009](0009-catalog-source.md) | Catalog generated from Git; live discovery only proposes | Accepted |
| [0010](0010-generators.md) | Own Strimzi generator first, SpecMesh export later | Accepted; SpecMesh export replaced by 0012 |
| [0011](0011-gitlab-free-approval-gate.md) | GitLab Free approval gate: API, own logic, scheduled sweep | Accepted |
| [0012](0012-provision-from-asyncapi-3.md) | Provision straight from AsyncAPI 3; no SpecMesh export, no TypeScript rewrite | Accepted |
| [0013](0013-generated-resources-in-the-merge-request.md) | Generated resources travel in the merge request; CI checks they are current | Accepted |
| [0014](0014-rules-from-the-platform-project.md) | The check reads its rules from the platform project, not the merge request | Accepted |
| [0015](0015-pluggable-topology-views.md) | Topology views: one neutral model, pluggable renderers and publishers | Proposed |
| [0016](0016-atlassian-cloud.md) | Confluence and Jira Cloud: read-only page publisher; Jira as an issue tracker for periodic controls | Proposed |
| [0017](0017-trial-run-harness-and-tier.md) | Trial run: Java harness, throwaway namespace with its own Kafka, opt-in gate | Accepted |
