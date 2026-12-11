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

## Shapes in detail

`{name}` matches lowercase letters and digits, with single hyphens between words:
`stock-reserved` and `orders2` pass, `StockReserved`, `stock_reserved`, `stock--reserved` and
`stock.reserved` don't. Use two placeholders, such as `{name}.{name}`, for a name with a dot.
`{version}` matches digits only, so write the `v` as literal text: `.v{version}` matches `.v1`.
`*` takes any text, dots included, so `{prefix}*` accepts every name that starts with a prefix.

A template must match the whole name. `{prefix}{name}` doesn't accept
`warehouse.stock-reserved.v1`; add `.v{version}` or a second template.

## Examples

| Convention | Template | Passes |
|---|---|---|
| Team prefix, name, version | `{prefix}{name}.v{version}` | `warehouse.stock-reserved.v1` |
| Environment first | `{environment}.{team}.{name}` | `prod.team-warehouse.stock-reserved` |
| Groups per service and purpose | `{principal}.{name}` | `warehouse-service.replay` |
| One shared group per team | `{team}-consumers` | `team-warehouse-consumers` |

Where an organization is moving from one convention to another, list both: a name passes when it
matches either, and the old template can be removed once no model uses it.

## Leaving parts out

Each key falls back on its own. A profile with only `naming.topic` keeps the default group rule,
and one with only `naming.group` keeps the default topic rule. Inside `teams`, an entry that sets
only `group` keeps the organization's topic templates for that team, and the reverse. Team keys are
the owner team ids used in `x-castle-owner` and the catalog.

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

## Upgrading from the prefix rule

Before templates, the topic rule was the control `naming-prefix`. It is now `topic-naming`, and
with no `naming` section it checks exactly what `naming-prefix` did. Two things change for an
existing setup:

- Anything that matches findings by control id, such as a CI filter or a dashboard, must use
  `topic-naming`.
- `group-naming` is new. Consumer groups were not checked before, and it applies from level 1,
  the default level of the example profile. Without a `naming` section it accepts the
  principal's name or `<principal>.<anything>`, so a model with a group such as
  `billing-reader` for principal `warehouse-service` now fails. Rename the group, or add a
  template that describes it.

`topic-naming` checks only the topics the model owns. A topic it reads from another team is that
team's to name, so a stricter template never reports it.
