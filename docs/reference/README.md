# Reference

What Castle reads, writes and runs, in one place. The concept pages explain why; these pages say
exactly what. Most of them are generated, and `ReferenceDocsTest` in `castle-cli` fails the build
when a generated page no longer matches its source, so they can't drift.

| Page | What it covers | Source |
|---|---|---|
| [CLI](cli.md) | Every `castle` command, its options and exit codes | Generated from the picocli commands |
| [Configuration files](config-files.md) | `profile.yaml`, `teams.yaml`, `catalog-sources.yaml`, break-glass overrides | Generated from `schema/` |
| [Data formats](data-formats.md) | `catalog.json`, `verdict.json`, approvals in and out, trial evidence | Generated from `schema/` |
| [CI variables](ci-variables.md) | Every `CASTLE_*` variable and the GitHub action's inputs | Written by hand, checked for coverage; inputs generated |
| Core API (Javadoc) | `io.github.gennady73.castle.Castle` and the types it returns | `./mvnw -pl castle-core javadoc:javadoc`, then open `castle-core/target/reports/apidocs/index.html` |
| [Model](../concepts/model.md) | AsyncAPI 3 with `x-castle-*` extensions | `schema/castle-model.schema.json` |

To regenerate after changing a command, a schema or the GitHub action:

```sh
./mvnw -q install -DskipTests
./mvnw -pl castle-cli test -Dtest=ReferenceDocsTest -Dcastle.docs.update=true
```

## Stability

Castle is 0.x. Within 0.x, fields may be added to any format; anything else may change in a minor
release and is listed in its release notes.

| Contract | Schema | Stability |
|---|---|---|
| Model (AsyncAPI 3 + `x-castle-*`) | [`castle-model.schema.json`](../../schema/castle-model.schema.json) | Provisional (open question 2 decided; extension names may still change) |
| `profile.yaml` | [`castle-profile.schema.json`](../../schema/castle-profile.schema.json) | Provisional |
| `teams.yaml` | [`castle-teams.schema.json`](../../schema/castle-teams.schema.json) | Provisional |
| `catalog-sources.yaml` | [`castle-catalog-sources.schema.json`](../../schema/castle-catalog-sources.schema.json) | Provisional |
| Break-glass overrides | [`castle-break-glass.schema.json`](../../schema/castle-break-glass.schema.json) | Provisional |
| `catalog.json` | [`castle-catalog.schema.json`](../../schema/castle-catalog.schema.json) | Provisional (ADR 0009) |
| `verdict.json` | [`castle-verdict.schema.json`](../../schema/castle-verdict.schema.json) | Stable within 0.x, additions only |
| Approvals in | [`castle-approvals.schema.json`](../../schema/castle-approvals.schema.json) | Stable within 0.x, additions only |
| Approval result | [`castle-approval-result.schema.json`](../../schema/castle-approval-result.schema.json) | Stable within 0.x, additions only |
| Trial evidence | [`castle-evidence.schema.json`](../../schema/castle-evidence.schema.json) | Provisional (ADR 0017) |
| CLI commands and exit codes | [cli.md](cli.md) | Exit codes stable; options provisional |
| `CASTLE_*` variables | [ci-variables.md](ci-variables.md) | Provisional |
| Core Java API (`Castle`) | Javadoc | Provisional; the five functions are what every surface uses |

There is no HTTP API yet. When `castle serve` is built (architecture, ADR 0003), its OpenAPI
contract will be written first and listed here.

## Schemas in the editor

The configuration schemas are strict: they reject keys Castle doesn't know, so a typo such as
`raiseIf` for `raise_if` shows up while typing instead of being silently ignored. Castle itself
ignores unknown keys, so the schemas never stop a pipeline.

The schemas use only local references, so they work offline. Copy `schema/` into the platform
project, or point at the files in a mirrored Castle repository.

**One file at a time** (VS Code with the Red Hat YAML extension, IntelliJ): put a comment on the
first line, as the example files do:

```yaml
# yaml-language-server: $schema=../schema/castle-profile.schema.json
```

**A whole platform project** (VS Code `.vscode/settings.json`):

```json
{
  "yaml.schemas": {
    "schema/castle-profile.schema.json": ["profile.yaml"],
    "schema/castle-teams.schema.json": ["teams.yaml"],
    "schema/castle-catalog-sources.schema.json": ["catalog-sources.yaml"],
    "schema/castle-break-glass.schema.json": ["catalog-break-glass*.yaml"],
    "schema/castle-model.schema.json": ["*.asyncapi.yaml"]
  },
  "json.schemas": [
    { "fileMatch": ["catalog.json"], "url": "./schema/castle-catalog.schema.json" }
  ]
}
```

IntelliJ: *Settings > Languages & Frameworks > Schemas and DTDs > JSON Schema Mappings*, one
mapping per file pattern above.
