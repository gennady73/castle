# Open questions

Updated 2026-12-08. Decisions already taken are in [adr/](adr/).

## Blocking phase 1 completion

1. **SpecMesh fit (phase 0 spike).** AsyncAPI 3 support, license, maintenance activity.
   Decides items 2 and 3.
2. **AsyncAPI version.** 2.6 (SpecMesh examples) or 3.0 (used by the code today).
3. **Model to resources.** SpecMesh as a library, or Castle's own generators. No generator is
   built yet.
4. **Control catalogue for levels 0 to 3.** Concrete rules and evidence per control.
   `controls.yaml` holds an illustrative set that the engine runs today.
5. **Source of team identity.** Forge groups (GitHub teams, GitLab groups) or a file in Git.
   Today: `members` in the catalog snapshot.
6. **Catalog snapshot source.** Strimzi CRs in Git, the Kafka Admin API, the schema registry;
   who refreshes it. The JSON format in the example is provisional.
7. **Where generated output goes.** CI commits CRs after merge, or the MR includes them.
8. **GitLab Free approval gate.** How the gate runs again after someone approves.
9. **Test bed.** kaas-demo is read-only; a fork or sandbox repository is needed on GitHub
   and GitLab.

## Small confirmations

- `x-castle` as the extension prefix (used by the code).
- Mermaid diagrams in the MR in phase 1 (implemented).
- Maven and JDK 21 (provisional, ADR 0006); jlink or GraalVM native image for distribution.
- Java package `io.github.gennady73.castle` (provisional).
- Name collision check for Castle and Metamorph.
- Definition of done: the phase 1 scenario runs end to end on GitHub and GitLab Free.

Decided since the first version of this list: the license is Apache 2.0 (ADR 0007).

## Can wait

- Load tool for the trial run (Java harness or xk6).
- Trial tier location per site.
- Evidence store product (ADR 0005 fixes the approach).
- SVG renderer and the KSTD-like look.
- Kafka Connect.
- Editor targets beyond Monaco.
