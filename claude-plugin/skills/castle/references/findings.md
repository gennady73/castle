# Findings: what each control wants

A finding names the file, line and column. Fix the model where the table says so. Where a person must
decide, say who and why. Controls run from their level up; a control missing from a verdict doesn't
apply at that level or isn't in the installed version.

| Control | From level | When it fails or asks | What to do |
|---|---|---|---|
| `model-valid` | 0 | Not valid AsyncAPI 3, or an unreadable `x-castle` field | Fix the syntax at the given line |
| `capacity-limits` | 0 | Partitions, retention, replicas or message size over the limit | Lower the value. The limit may come from the classification (`limits.byClassification`). A real need for more is the platform team's decision |
| `replication-floor` | 0 | Too few replicas, or `min.insync.replicas` not below replicas | Raise replicas, or lower `min.insync.replicas` |
| `partitions-not-reduced` | 0 | Fewer partitions than the topic has, also when the count was dropped from the model | Restore the current count. Kafka can't reduce it |
| `throughput-budget` | 0 | Peak load over the topic's budget, or no rates from level 3 | Declare measured or expected rates. Don't shrink them to fit; ask the platform team for budget |
| `team-throughput-budget` | 0 | The team's topics together exceed its budget | Same as above, for the whole team |
| `readers-approve-removal` | 0 | The change removes a topic another service reads | Each reading team approves. Better to move the readers first |
| `owner-exists` | 1 | No `x-castle-owner`, or a team not in the catalog | Use a team id from the catalog. A new team is added by the platform team |
| `topic-naming` | 1 | A new topic doesn't match `naming.topic` | Rename to fit the template and prefix shown in the finding |
| `principal-declared` | 1 | An operation has no `x-castle-access.principal` | Name the service account that runs it |
| `group-naming` | 1 | A consumer group doesn't match `naming.group` | Rename the group. On a live consumer a new group starts without its committed offsets, so warn about that |
| `request-recorded` | 1 | Informational | Nothing |
| `purpose-and-schema` | 2 | A new topic has no purpose or message, or a message has no payload | Add them; get the purpose confirmed |
| `message-key-declared` | 2 | Notice only: several partitions and no declared key | Declare `bindings.kafka.key` on the message, or `key: { type: 'null' }` when order doesn't matter |
| `schema-compatible` | 2, earlier with a registry | The registry refuses the new schema, or gives no answer | Make the change compatible, for example with a default for a new field, or start a new topic version |
| `classification-declared` | 2 | A new topic has no classification, or one the profile doesn't list | The team chooses; explain what each value costs in limits and reviews |
| `owner-approves-access` | 3 | Reads or writes another team's topic | The owning team approves. A FAIL here means the catalog has no valid owner, which the platform team fixes |
| `least-privilege-acls` | 3 | A wildcard or parameter in a principal, group or topic | Use exact names |
| `readers-approve-partitions` | 3 | More partitions on a topic others read | Each reading team approves, because keys move to other partitions |
| `trial-run` | 3, when the profile requires it | No passing trial evidence for this model hash | The trial job runs in the trial tier. Preview its load and thresholds with the command below |
| `not-self-approved` | 4 | Nobody but the requester approved | Another person approves |
| `classification-ok` | 4 | A sensitive or secret topic | Security approves |
| `classification-not-lowered` | 4 | A topic's classification goes down, or data read from a more sensitive topic is written to a less sensitive one | Security approves. Raising the output topic's classification may be the right fix |
| `access-recertified` | 5 | Scheduled: existing grants are due for review | The owning team confirms them in its issue |
| `no-drift` | 5 | Scheduled: the cluster differs from Git | See the drift section of [questions.md](questions.md) |

```sh
castle trial plan services/warehouse-service.asyncapi.yaml --profile platform/profile.yaml
```

## Approvals that seem to be missing

The report says an approval is missing although someone clicked Approve. Usual reasons:

- The requester never counts.
- The approver isn't a member of the required team in the catalog, or the catalog is out of date.
- The approval came before the latest push. On GitLab Free the approver revokes it and approves again.
- On GitLab the approvals job is updated by a scheduled sweep, so it can lag by several minutes.

With the verdict from `castle check --out` and the approvers written to a file, `castle approvals`
gives the same decision and names each approval it didn't count. It records nothing.

```sh
castle approvals --verdict /tmp/verdict.json --approvals /tmp/approvals.json --catalog platform/catalog.json
```

The file is `{ "requester": "wen", "approvers": ["olivia"] }`. Only real approvals from the merge
request go in it, unless the person asks a what-if question; then label the answer as one.
