# Castle trial tier

Evidence before approval ([concept](../../docs/concepts/trial-run-and-approval.md),
[ADR 0017](../../docs/adr/0017-trial-run-harness-and-tier.md)).

## OpenShift

`openshift/trial-tier.sh` needs `oc` (logged in), Java 21 and `CASTLE_JAR`.

```sh
export CASTLE_JAR=castle-cli/target/castle.jar
ns=castle-trial-$CI_PIPELINE_ID
castle trial plan services/warehouse-service.asyncapi.yaml --profile platform/profile.yaml --out plan.json
openshift/trial-tier.sh up   "$ns" platform/profile.yaml catalog.json services/orders-service.asyncapi.yaml services/warehouse-service.asyncapi.yaml
openshift/trial-tier.sh run  "$ns" plan.json castle/          # castle/evidence.json, measurements.json, trial.log
openshift/trial-tier.sh down "$ns"
```

| File | What it is |
|---|---|
| `openshift/tier.yaml` | Namespace with `castle.io/trial` and `castle.io/expires`, quota (no PVCs), limit range, egress policy for the harness, three-broker ephemeral Kafka with SCRAM and simple authorization, the `castle-trial-feeder` and `castle-trial-nobody` users |
| `openshift/harness-pod.yaml` | The harness pod: OpenJDK 21 runtime, each principal's Strimzi user Secret mounted at `/creds/<principal>` |
| `openshift/cleanup-cronjob.yaml` | Deletes trial namespaces past their `castle.io/expires` time. Install once per cluster |
| `openshift/trial-tier.sh` | `up`, `run`, `down` |

Pass the model of every topic the trial reads to `up`, so the topic exists in the tier. The
generated resources are re-targeted at the trial cluster (`castle-trial`) and SCRAM, so the
ACLs under test are the ones the merge request deploys.

Brokers get 2 CPUs each: with 1 CPU on the shared sandbox, a 600 msg/s producer measured
255 to 432 ms produce p99 against the 200 ms default.

What CI needs: a service account that may create namespaces with the `castle.io/trial` label and
Strimzi resources in them, and a Strimzi operator that watches all namespaces (or the trial ones).

With OLM and an OperatorGroup that lists namespaces, the operator stops working for every namespace
it watches while a listed namespace does not exist: on the sandbox it crash-looped for 4.5 minutes,
and nothing reconciled the shared cluster meanwhile. Create the trial namespace before adding it to
the OperatorGroup, and remove it from the list before deleting the namespace. Better, give trials an
operator that watches all namespaces, so no trial changes the shared operator.

On Windows with Git Bash, don't set `MSYS_NO_PATHCONV=1` for `up`: Java then resolves the
temporary folder differently from the script and the generated files land elsewhere.

## GitLab job

```yaml
castle-trial:
  stage: test
  needs: [castle-check]
  script:
    - ns="castle-trial-${CI_PIPELINE_ID}"
    - java -jar castle.jar trial plan "$CASTLE_MODEL" --profile "$CASTLE_PROFILE" --out castle/plan.json
    - integrations/trial/openshift/trial-tier.sh up "$ns" "$CASTLE_PROFILE" "$CASTLE_CATALOG" $CASTLE_TRIAL_MODELS
    - integrations/trial/openshift/trial-tier.sh run "$ns" castle/plan.json castle/ || rc=$?
    - java -jar castle.jar trial evidence --plan castle/plan.json --measurements castle/measurements.json
        --link "$CI_JOB_URL/artifacts/browse/castle" > castle/evidence.md || true
    - java -jar castle.jar gitlab note --file castle/evidence.md --name trial
    - exit ${rc:-0}
  after_script:
    - integrations/trial/openshift/trial-tier.sh down "castle-trial-${CI_PIPELINE_ID}" || true
  artifacts:
    when: always
    paths: [castle/plan.json, castle/measurements.json, castle/evidence.json, castle/trial.log]
```

Then give the gate the evidence: `castle gitlab gate --verdict castle/verdict.json --evidence castle/evidence.json`,
with `needs: [castle-check, castle-trial]`, and run the sweep with `--trial-job castle-trial`.
