# 0003. Monaco over stateless HTTP, no LSP in the browser

Status: Proposed, pending a one to two day spike

## Context

Monaco is the preferred web editor. Bridging a Java language server into Monaco needs
monaco-languageclient and a stateful WebSocket session per user. That layer has had breaking
major releases and was judged fragile.

## Decision

| Concern | Mechanism |
|---|---|
| Static completion, validation, hover | monaco-yaml in the browser, from `schema/castle-model.schema.json` |
| Value completion | Monaco `registerCompletionItemProvider` calling `POST /complete` |
| Diagnostics | Debounced `POST /check`, verdict ranges shown with `setModelMarkers` |
| Quick fixes | `registerCodeActionProvider`, Java returns text edits |
| Preview | `POST /diagram` |

Every call sends the whole model. The Java side keeps no session state.

## Consequences

- The core already returns source ranges and has `check`, `complete` and `diagram` functions,
  so the HTTP layer is thin.
- IDE support later means a separate LSP4J language server over stdio, wrapping the same core.

## Spike

Monaco + monaco-yaml + a Java `/check` endpoint on the Orders example, with markers while typing.
