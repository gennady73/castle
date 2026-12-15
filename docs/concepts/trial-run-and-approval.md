# Trial run and approval

Approval in Castle rests on evidence. Before anyone approves, the requested
design runs in a trial tier, and the result goes into the verdict that
approvers read.

## Why "trial run" and not "canary"

A canary means real production traffic. An auditor will read the word that
way. A trial run uses no production data and no production cluster.

## The flow

```
model in editor
  -> completion and linter (local)
  -> request check (CI): level, machine controls, required approvals
  -> trial run (trial tier): load, latency, lag, error rate, negative tests
  -> evidence attached to the merge request, tied to the model hash
  -> human approvals required by the level
  -> merge
  -> generated resources applied by the existing GitOps pipeline
```

At levels 0 to 2 the chain may have no human step, and one person can go from
design to deploy. From level 3 up, the profile requires other people to approve.

## Trial tier

- A separate namespace or cluster, provisioned automatically.
- A time-to-live and automatic cleanup.
- Its own quota, so trial runs don't compete with each other or with the
  request check's own test account.
- Synthetic or masked data only. Real data before approval breaks the
  compliance intent.
- No outbound calls, so the same tier works on air-gapped sites.

On OpenShift, `integrations/trial/openshift/` implements this as one namespace per trial with
its own three-broker ephemeral Strimzi Kafka ([ADR 0017](../adr/0017-trial-run-harness-and-tier.md)).

## Thresholds

`castle trial plan` derives them from the model, and from the profile's `trial` section where
the model says nothing:

| Check | Of | Pass when | From |
|---|---|---|---|
| Throughput | each `send` operation | achieved msg/s >= rate x peakFactor x `minThroughputRatio` (0.95) | `x-castle-rates` |
| p99 produce latency | each `send` | <= `maxProduceP99Ms` (200) | profile |
| Error rate | each `send` | <= `maxErrorRate` (0) | profile |
| p99 end-to-end latency | each `receive` | <= `maxEndToEndP99Ms` (1000) | profile |
| Consumer lag | each `receive` | <= `maxConsumerLag` | `x-castle-rates.maxConsumerLag`, else profile (10000) |
| Delivered | each `receive` | received >= 99% of what was sent to the topic during the run | Castle |

A topic the model only reads gets a synthetic feed from `castle-trial-feeder`, so its consumer
has data. Messages carry the run id, so only this run's messages count.

Negative tests prove the access design. Each must be refused by the broker:

- a reader cannot write to the topic it reads;
- a reader cannot read with a consumer group it was not granted;
- a writer cannot read the topic it writes;
- `castle-trial-nobody`, which authenticates but holds no grant, can neither read nor write.

"Cannot read" tests read the partitions without a consumer group, so the topic permission is
what the broker refuses, not the group.

## Profile

```yaml
trial:
  required: true            # level 3 and up: approvals wait for passing evidence (default false)
  durationSeconds: 60
  warmupSeconds: 10         # left out of the latency percentiles (connections, leader elections)
  minThroughputRatio: 0.95
  maxProduceP99Ms: 200
  maxEndToEndP99Ms: 1000
  maxErrorRate: 0
  maxConsumerLag: 10000
  feedMessagesPerSecond: 10
```

## Commands

```sh
castle trial plan model.yaml --profile profile.yaml --out plan.json
castle trial run --plan plan.json --client-config client.properties --credentials /creds \
    --out measurements.json --evidence evidence.json          # in the trial tier; exit 0 PASS, 1 FAIL
castle trial evidence --plan plan.json --measurements measurements.json --out evidence.json --link "$ARTIFACT_URL"
castle approvals --verdict verdict.json --approvals approvals.json --catalog catalog.json --evidence evidence.json
```

`castle gitlab gate` and `castle github gate` take `--evidence` too, and `castle gitlab sweep`
reads it from the trial job's artifact with `--trial-job castle-trial`.

## Load tool

A small Java harness in Castle (`castle-trial`, [ADR 0017](../adr/0017-trial-run-harness-and-tier.md)).
[xk6-kafka](https://github.com/mostafa/xk6-kafka) remains a good tool for capacity tests beyond a
design's own rates, outside Castle.

## Evidence

- `evidence.json`: model, model hash, profile hash, plan hash, run id, tier, start and end, and
  per check the expected value, the measured value and pass or fail.
- Stored with the merge request and in the evidence bundle.
- Keyed by the model hash. If the model changes, the evidence is stale and the
  trial must run again.
- Summarized in the verdict, so the approver sees pass or fail per threshold.
- At level 5, signed and tamper-evident.

## How much to trust it

A trial tier is not production. It proves the design is consistent, the ACLs
work, and the expected load fits the requested partitions and quotas. It does
not prove production capacity. That is still the platform's job, through the
shared-capacity controls.

## Approval

The request check reports `level` and `required_approvals`. The forge adapter
enforces them:

- On GitHub, through a required status and CODEOWNERS where that fits.
- On GitLab Premium or Ultimate, through generated approval rules.
- On GitLab Free, where approvals don't block a merge, through Castle's own
  approval gate job plus protected branches.

The requester never counts as an approver.
