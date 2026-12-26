# Governance ladder

The core of Castle. It turns seven governance intents into a ladder of levels,
and the ladder into an algorithm that the request check runs.

## Seven intents

Approval processes differ from company to company, but they all try to secure
the same intents. What changes is the weight each one gets and the tool that
carries it.

| Intent | What every organization wants to know | What happens when it is skipped |
|---|---|---|
| Ownership | Who answers for this topic and its data | Orphaned topics, data with no documented source or owner |
| Purpose | What the data is and why it exists | Confused consumers, duplicate topics for the same data |
| Access control | Who may read or write it | Over-broad ACLs, access granted by whoever has admin rights |
| Shared capacity | Will it hurt the cluster or the budget | Noisy neighbours, retention and partition sprawl |
| Compliance | Is the data sensitive or regulated | Personal data in unreviewed topics, retention that breaks policy |
| Separation of duties | Did someone other than the requester agree | Self-approved changes nobody else saw |
| Traceability | Who asked, who agreed, when and why | No answer for an auditor or an incident review |

The intents depend on each other:

- Purpose and access control need ownership. Someone must keep the description
  true and decide who reads the data.
- Separation of duties needs traceability, or it can't be proven.
- Compliance needs almost everything else.
- Shared capacity stands alone. It protects the platform, not the data.

Of the 128 possible subsets, only those whose dependencies are met are real
choices. They form a ladder.

## Levels 0 to 5

Each level adds to the level below it.

| Level | Name | Adds | Typical organization |
|---|---|---|---|
| 0 | Protect the cluster | Shared capacity | Ops-led early adoption. Where the ownership failure starts |
| 1 | Accountable | Ownership, traceability | Minimum viable governance. Fully automatable |
| 2 | Discoverable | Purpose | Teams that want reuse of each other's data |
| 3 | Owner-controlled sharing | Access control | Many teams consuming each other's data |
| 4 | Regulated | Separation of duties, compliance | Banks, health, public sector |
| 5 | Zero trust | Time: approvals expire and are checked again | Defence, critical infrastructure, classified networks |

Level 5 adds no new intent. Levels 1 to 4 check everything once and trust it
afterwards. Level 5 assumes approval goes stale:

| Level 4 | Level 5 |
|---|---|
| Access is approved once | Access expires and the owner certifies it again, for example every 90 days |
| Long-lived passwords or certificates | Short-lived credentials tied to workload identity |
| Standing admin rights | No standing admin rights. Emergency access needs two people and is logged |
| The approved request is trusted | The running cluster is compared with the approved state, and drift raises an alarm |
| Controls apply to the topic | Controls can reach fields: masking or encrypting sensitive fields |
| Evidence is kept | Evidence is signed and tamper-evident |

Recommended floor: level 1. It is cheap, fully automatable and prevents the
most common failure, a topic with no owner.

## Speed, control, cost

The seven intents don't compete with each other. Together they compete with the
cost of getting a resource: speed, control and cost, pick two. Automation
partly breaks that triangle. Machine checks (owner exists, capacity limits, not
self-approved, traceability) cost almost nothing per request. Human judgment
(what the data means, whether its classification is right, whether a consumer
should get access) is where the trade-off really sits. Castle automates the
first group and spends human approval only on the second.

## From ladder to algorithm

### Control catalogue

Each control is one row: the intent it serves, the lowest level that needs it,
whether a machine or a person performs it, when it runs, and what evidence it
leaves. The catalogue is part of Castle and the same for every organization.

```yaml
controls:
  - id: capacity-limits       # shared capacity
    level: 0
    by: machine
    when: request
  - id: replication-floor     # shared capacity
    level: 0
    by: machine
    when: request
  - id: owner-exists          # ownership
    level: 1
    by: machine
    when: request
    evidence: owner team id
  - id: principal-declared    # access control
    level: 1
    by: machine
    when: request
  - id: group-naming          # ownership
    level: 1
    by: machine
    when: request
  - id: request-recorded      # traceability
    level: 1
    by: machine
    when: request
  - id: purpose-and-schema    # purpose
    level: 2
    by: machine
    when: request
  - id: owner-approves-read   # access control
    level: 3
    by: human:data-owner
    when: request
  - id: least-privilege-acls  # access control
    level: 3
    by: machine
    when: request
  - id: not-self-approved     # separation of duties
    level: 4
    by: machine
    when: request
  - id: classification-ok     # compliance
    level: 4
    by: human:security
    when: request
  - id: access-recertified    # zero trust
    level: 5
    by: human:data-owner
    when: every 90d
  - id: no-drift              # zero trust
    level: 5
    by: machine
    when: daily
```

This list is illustrative; the catalogue Castle ships is
[controls.yaml](../../castle-core/src/main/resources/castle/controls.yaml). Phase A of the
controls proposal added `replication-floor`, `principal-declared`, `group-naming` and
`least-privilege-acls`, turned the prefix rule into `topic-naming` with
[naming templates](naming.md), and extended `capacity-limits` to `retention.bytes` and
`max.message.bytes`. Phase B added `throughput-budget` (peak write load per topic from
`x-castle-rates` against `limits.maxBytesPerSecond`) and `schema-compatible` (asks the schema
registry, see [running in CI](../running-in-ci.md#schema-compatibility)). Both fail from level 3
when their data is missing, and add a notice below it. `schema-compatible` is marked `early` in the catalogue: it
also runs below level 2 when CI reaches a registry, since an incompatible schema fails the
deployment at any level. Phase C moved `classification-declared`
from level 4 to level 2: classification drives the `raise_if` rules and the limits below, so a
topic without one would silently get the general limits and stay below level 4. In dev any
allowed value passes.

Three controls guard changes to existing topics and the data in them. `partitions-not-reduced`
(level 0) fails a lower partition count, which Kafka can't apply. `readers-approve-partitions`
(level 3) asks the reading teams before a higher one, since it changes which partition each key
goes to. `classification-not-lowered` (level 4) asks security before a service writes data it
read from a more sensitive topic to a less sensitive one, or lowers a topic's classification. It
compares by the order of the profile's `classifications`, so list them least sensitive first.

`message-key-declared` (level 2) leaves a notice when a topic with several partitions has a
message without a declared key; see [the model](model.md).

Limits can be tightened per classification. For each limit, a topic gets the tighter of the
general value and its classification's value (for `minReplicas`, the higher one):

```yaml
limits:
  maxRetentionMs: 604800000          # 7 days for every topic
  byClassification:
    sensitive: { maxRetentionMs: 259200000 }                       # 3 days
    secret:    { maxRetentionMs: 86400000, maxRetentionBytes: 1073741824 }
```

Phase C also added `team-throughput-budget`: the owner team's total peak write load over all
its topics stays within `limits.teamBudgets.<team>`, else `limits.teamMaxBytesPerSecond`. The
total takes each existing topic's peak from the catalog (the Strimzi generator writes it as the
`castle.io/peak-bytes-per-second` annotation, and `castle catalog build` reads it back) and this
model's own load for the topics it writes.

Below level 3, an operation or catalog topic without rates uses the profile's default rate, with
a notice, so early dev work isn't blocked; quotas use it too. From level 3 rates must be declared,
so the default never reaches prod:

```yaml
defaults:
  rates: { messagesPerSecond: 10, avgMessageBytes: 1024 }   # peakFactor defaults to 1
limits:
  teamMaxBytesPerSecond: 20971520     # 20 MiB/s per team
  teamBudgets: { team-orders: 52428800 }
```

`access-recertified` (level 5) runs from a schedule and only reports: each owning team gets an
issue listing every other team's grants on its topics, and confirms them by ticking and closing
it. The period is 90 days by default, set in the profile and shorter per classification, between
1 and 365 days:

```yaml
recertify:
  days: 90
  byClassification: { secret: 30 }
```

`no-drift` (level 5) and `unused-resources` (dev and test) are scheduled scans, `castle scan drift`
and `castle scan unused`. They compare the cluster, read through the Kafka Admin API, with the
GitOps folders, and only report. See [GitLab](../../integrations/gitlab/README.md#drift-and-unused-topics).

### Organization profile

The per-organization plug-in. It sets a default level and rules that raise it.

```yaml
profile:
  default: 1
  raise_if:
    env=prod: 3
    classification=sensitive: 4
    classification=secret: 5
roles:
  human:data-owner: owner team of the topic
  human:security: group security-reviewers
  human:platform: group platform-team
```

### At request time (the request check)

```
level    = max(profile.default, every raise_if rule the request matches)
required = all controls where control.level <= level and control.when == request
run every machine control        -> any fails: verdict FAIL, with reasons
list every human control         -> required approvals
verdict  = PASS if none are needed, else NEEDS_APPROVAL(list)
merge only when verdict is PASS and every required approval is recorded
write evidence {request, model hash, level, controls, results, approvers}
```

The verdict therefore carries two fields beyond pass or fail: `level` and
`required_approvals`. The requester never counts as an approver.

### At runtime (scheduled)

Run the controls whose `when` is not `request`, such as recertification and
drift. A failure opens a finding. At level 5 it can revoke access.

### For design and audit

The achieved level is the highest level L where every control up to L passes.
The same table serves as an architecture checklist ("which controls do we
implement at all?") and as a live score per tenant.
