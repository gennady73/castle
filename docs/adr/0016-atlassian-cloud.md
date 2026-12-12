# 0016. Confluence and Jira Cloud

Status: Proposed, 2026-12-12. Builds on 0005, 0011 and 0015.

## Context

Many organizations keep architecture pages in Confluence and track work in Jira. Castle's source
of truth is Git, and its gate is the merge request (0011). The question is where Atlassian tools
add something without becoming a second place where decisions are made.

## Decision

1. **Git and the merge request stay the only source of truth and the only gate.** Confluence and
   Jira never approve, block or change a definition.
2. **Confluence is a publisher (0015).** `castle-atlassian` provides the `confluence` topology
   publisher. After a merge to the default branch, CI keeps one generated "do not edit" page per
   profile entry: the catalog diagram, a services table, a topics table with producers and
   consumers (principal and group), and the diagram source.
   - Confluence Cloud does not draw Mermaid, so the page shows an attached image made by an
     `image-command` (such as `mmdc -i {in} -o {out}`) and falls back to the source when none is set.
     The command runs without Castle's or the CI's secrets in its environment (`CASTLE_*`,
     `CI_JOB_*` and any variable named like a token, secret, password or key), because it is often
     a tool fetched at run time.
   - A hash of the body and image is kept in the page property `castle-topology-hash`; an unchanged
     view writes nothing and adds no page version.
   - Profile: `{ to: confluence, scope: catalog, format: mermaid, space: KAAS, page: "Kafka topology",
     parent: <page id>, image-command: "...", image-format: svg|png, image-width: 1200 }`.
   - Secrets only from the environment: `CASTLE_CONFLUENCE_USER` (account email) and
     `CASTLE_CONFLUENCE_TOKEN` (API token). The site comes from `url` or `CASTLE_CONFLUENCE_URL`.
3. **Jira is an issue tracker for periodic controls** (scope to be confirmed): recertification
   rounds and drift or unused findings may open Jira issues instead of GitLab issues, chosen in the
   profile, with the same report-only rules. The closed issue is the evidence (0005). Linking merge
   requests to Jira keys is left to Jira's own GitLab integration.
4. Both use the Cloud REST APIs over basic auth with an API token, through the JDK HTTP client,
   with no Atlassian SDK.

## Consequences

- Readers who never open GitLab get a current picture of the catalog, and nobody edits it by hand.
- A page someone edits anyway is replaced on the next run that changes the view.
- The CI job needs an image renderer (Mermaid CLI and a headless browser) only if images are wanted.
- Data Center and Server are not covered; their REST paths differ.
