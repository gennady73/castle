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

## Thresholds

Taken from the model's `x-castle-rates`:

- Throughput: sustained messages per second at the expected peak.
- p99 produce and end-to-end latency.
- Consumer lag under load.
- Error rate.

Negative tests prove the access design, for example "the consumer cannot
write" and "an unknown principal is denied".

## Load tool

Pick one, not two. Candidates are [xk6-kafka](https://github.com/mostafa/xk6-kafka)
(supports SASL/SCRAM, TLS and Avro, and k6 pass/fail thresholds; maintained by
its author, not by the k6 team) and a small Java client harness. The choice is
an [open question](../open-questions.md).

## Evidence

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
