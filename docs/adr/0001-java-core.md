# 0001. Java core, TypeScript only for the web front end

Status: Accepted, 2026-12-08

## Context

Castle needs a model parser, a policy engine, generators, a trial harness and editor support.
The Kafka ecosystem (Kafka clients, Kafka Connect, Strimzi's API model, SpecMesh) is Java.
The AsyncAPI reference tooling and Monaco are TypeScript.

## Decision

The core, the CLI, generators and the trial harness are Java. TypeScript is used only for the
web front end (Monaco, preview pane) and talks to Java over a narrow, stateless HTTP API.
No business rules live in TypeScript. The JSON Schema of the model is the shared contract.

## Consequences

- SpecMesh can be reused as a library if phase 0 confirms the fit.
- A Java client harness can replace xk6 for trial runs: one language, but we build reporting.
- Kafka Connect support (phase 4) is native.
- From phase 2 the project has two languages. The boundary is kept narrow on purpose.
- Java AsyncAPI parsers are community projects, so Castle reads the AsyncAPI subset it needs itself.
