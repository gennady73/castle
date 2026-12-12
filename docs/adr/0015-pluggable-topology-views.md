# 0015. Topology views: one neutral model, pluggable renderers and publishers

Status: Proposed, 2026-12-12. Extends 0004.

## Context

`castle diagram` draws one service and the topics it touches. Platform teams, reviewers and
architects also want the bigger picture: which services produce and consume which topics, which
team owns each, the schema on each topic, the principal and group each client uses (the ACL),
and where an approval stands, for one merge request or for the whole catalog.

Three ways were weighed:

- **A diagram committed with the request** (a README with Mermaid in the merge request). It makes
  the merge request self-contained, but it is a second copy of facts the models already hold and
  it mixes definitions with presentation: a change of colour, grouping or wording becomes a
  merge request that changes no logic.
- **Hand-drawn diagrams** (draw.io, UML, Excalidraw in the KSTD style). Good for curated
  architecture pages, but they hold coordinates, diff badly and drift from the models
  (see [editor and preview](../concepts/editor-and-preview.md)).
- **Generated views.** The models and the catalog in Git stay the only source of truth, and
  every picture is a build output.

Organizations differ in where documentation lives: merge request notes, Confluence, Backstage
TechDocs, EventCatalog, a wiki. Some want Mermaid, others PlantUML, Graphviz or draw.io.

## Decision

1. **Views are generated, never committed.** No diagram file travels in a merge request.
   Visual choices (colours, grouping, layout direction) belong to the renderer and its options,
   so restyling never touches a team's definitions.
2. **One neutral topology model in `castle-core`.** `TopologyBuilder` turns a set of models, an
   optional set of base models (the state before the change), the catalog and an optional
   approval result into a `Topology`: teams, services, topics (owner, classification, settings,
   messages), links (produces or consumes, principal, group, rate), what the change adds or
   removes, and the approvals. The builder is pure and its output is sorted, so the same input
   always gives the same text and a view only changes when the topology does.
3. **Renderers are plug-ins.** `TopologyRenderer` turns a `Topology` into text for one format.
   Castle ships `mermaid` (grouped by owning team) and `json` (the model itself, for any tool
   that wants to draw its own picture). Further renderers (PlantUML, Graphviz DOT, draw.io XML
   with automatic layout) implement the same interface. Castle finds them with Java's
   `ServiceLoader`, so an organization can add one by putting a jar next to `castle.jar`
   without changing Castle.
4. **Publishers are plug-ins too.** `TopologyPublisher` (in `castle-core`, interface only) takes
   rendered text and puts it somewhere. Castle ships `mr-note` (GitLab note or GitHub comment)
   and `file`; Confluence, Backstage or another portal come as further publishers found through
   `ServiceLoader`. The platform profile chooses them per scope under `diagram.publish`, for
   example a change view in the merge request note and a catalog view on a Confluence page
   updated after each merge. Publishers do I/O, so their implementations live outside
   `castle-core`, read secrets from environment variables and leave a target untouched when its
   content is already the same.
5. **`castle topology`** is the command: models or directories in, one view out
   (`--format`, `--base`, `--catalog`, `--approvals-result`, `--markdown`), or, with
   `--publish --profile ... --scope change|catalog`, every matching profile target.
   `castle diagram` stays as it is for the single-service view.

## Consequences

- Reviewers see the change in context: the services around it, the owning teams and which
  approvals are still missing, in the merge request, without anyone drawing it.
- A catalog-wide view needs the models of every service in one place (a platform repository or
  a CI job that collects them). Topics known only from the catalog appear without clients.
- The JSON output is a contract for outside tools. It carries `formatVersion` and changes to it
  follow the usual compatibility rules.
- Hand-drawn diagrams remain welcome for architecture pages; Castle does not read or write them.
