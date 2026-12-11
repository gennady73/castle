# Naming rules

Naming conventions differ between organizations, and between large teams in one organization.
Castle doesn't fix one convention. The profile states it as templates, and two controls enforce
them:

- `topic-naming` (level 1): the address of every new topic the model creates.
- `group-naming` (level 1): the consumer group of every `receive` operation
  (`x-castle-access.group`, which defaults to the principal).

```yaml
profile:
  naming:
    topic: "{prefix}{name}.v{version}"           # one template, or a list
    group: ["{principal}", "{principal}.{name}"]  # a name passes when it matches any one
    teams:                                        # a team that keeps its own convention
      team-payments:
        group: "payments.{principal}.{name}"
```

A team entry replaces the list it names for models owned by that team, and inherits the other.

## Placeholders

| Placeholder | Stands for |
|---|---|
| `{prefix}` | Any of the owner team's prefixes in the catalog, such as `warehouse.` |
| `{team}` | The owner team id (`x-castle-owner`) |
| `{principal}` | The operation's principal (`x-castle-access.principal`); groups only |
| `{environment}` | `x-castle-environment` |
| `{name}` | One lowercase word or kebab-case words: `stock-reserved` |
| `{version}` | A number |
| `*` | Any text, at least one character |

Everything else is literal. An unknown placeholder, such as `{principle}`, makes the profile fail
to load, so a typo can't turn a rule off.

## Defaults

Without a `naming` section the rules are the ones Castle used before templates: topics
`{prefix}*`, groups `{principal}` or `{principal}.*`. If the owner team has no prefixes and
every topic template uses `{prefix}`, the topic rule is skipped.

## Findings

A finding shows the templates and the values they were filled with, at the line of the name:

```
x topic-naming  ownership  FAIL
    warehouse-service.asyncapi.yaml:19:14: Topic 'warehouse.StockReserved' does not follow the
    naming rule '{prefix}{name}.v{version}' (prefix: warehouse.)
```

Templates decide the shape of a name. `least-privilege-acls` (level 3) separately rejects
wildcards and parameters in the names that become ACLs.
