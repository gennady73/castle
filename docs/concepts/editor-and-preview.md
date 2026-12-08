# Editor and preview

Castle works like a Markdown editor with a live preview, as in VS Code or
PyCharm. The text model is on the left. A diagram on the right redraws as you
type. The preview is never edited directly.

## Why not edit the diagram

Two-way sync between diagrams and models is where most attempts fail (UML
round-trip tools are the classic case):

- A drawing holds things the model doesn't: layout, free text, loose arrows
  whose meaning is ambiguous.
- Diagram files (Excalidraw JSON, draw.io XML) are unreadable as diffs, so a
  reviewer can't approve them.
- Concurrent edits to the model and the drawing produce conflicts nobody can
  resolve.

KSTD, the Kafka Streams Topology Design notation, confirms this: its diagrams
carry no metadata (none of the 678 elements in its v1.0.0 Excalidraw library
uses `customData`), and its modelling language is not released. Its value for
Castle is as a visual notation and label convention for the generated diagram.

What is lost is drag-and-drop editing on a canvas. Quick fixes cover most of it.

## Mapping to editor concepts

| Editor concept | Castle |
|---|---|
| Markdown source | The model (AsyncAPI plus `x-castle`) |
| Preview pane | Generated diagram in KSTD style, at one of three levels of detail |
| Scroll sync | Click-to-source: clicking an element jumps to its line in the model |
| Code completion | Offers valid values while typing |
| Linter squiggles | The request check, run locally |
| Quick fix | A form or menu action that writes model text for you |
| Run button | The trial run, with evidence in a panel |
| Commit and push | A merge request, followed by the approval chain for the level |

## Three views

| View | For | Shows | Source |
|---|---|---|---|
| Simple | Developer | Apps, topics, records, owner, rates | The model as written |
| Decisions | Architect | Simple view plus overrides only (partitions, retention, store type, quotas) | The model as written |
| Full | Review and audit | Everything, defaults included (internal topics, changelogs, default configs) | Generated, read-only |

Defaults are hidden. Overrides are shown and highlighted.

## Code completion and the linter are different features

They work at opposite moments, and both read the same schema and profile.

| | Code completion | Linter |
|---|---|---|
| When | While typing, before a mistake | After writing, on what is there |
| Question | "What may I write here?" | "Is what I wrote allowed?" |
| Examples | Owner teams that exist, topic names under the tenant prefix, retention values within the level's limits, schema subjects already registered, topics a consumer can subscribe to | Missing owner, name outside the prefix, partitions over quota, incompatible schema change |
| Source | Schema plus catalog (teams, topics, schemas) | Schema plus request-check rules |

Completion carries most of the value: a developer offered only valid choices
rarely produces a rejected request.

### Building completion, cheapest first

1. **Static.** Publish a JSON Schema for the model. YAML-aware editors (the VS
   Code YAML extension, IntelliJ) complete field names and enum values with no
   custom code.
2. **Dynamic.** A small language server fills values from the catalog: teams,
   topics, subjects. On air-gapped sites it reads a local snapshot of the catalog.
3. **Level-aware.** The profile filters the offers. At level 4, only approved
   classifications appear and production retention is limited to the allowed range.

### The linter

The linter is the request check, packaged to run locally. It is the same code
as in CI, so a request that is clean in the editor is clean in CI, unless the
catalog changed in between.

The CI check remains the final word. An editor can't be trusted to enforce anything.

## Quick fixes

Structured edits offered on a diagnostic or from a menu, for example:

- "Add consumer" on a topic: writes an operation and an access entry.
- "Set retention" within the allowed range.
- "Raise partitions to match expected rate".
- "Add owner" from the catalog's team list.

Each quick fix writes model text. The diff is what gets reviewed.

## Precedents

Mermaid and PlantUML do text-to-diagram in a preview. Structurizr (C4 model) is
the closest match: one model, several views at different detail levels,
generated diagrams, and layout kept separate from the model.
