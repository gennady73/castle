#!/usr/bin/env bash
# Castle trial tier on OpenShift: up, run, down. Needs oc (logged in), java 21 and CASTLE_JAR.
#
#   trial-tier.sh up   <namespace> <profile.yaml> <catalog.json> <model.yaml>...
#   trial-tier.sh run  <namespace> <plan.json> <out-dir>
#   trial-tier.sh down <namespace>
#
# 'up' creates the namespace with its quota, TTL and egress policy, a three-broker ephemeral Kafka,
# the feeder and nobody users, and the KafkaTopic and KafkaUser resources that 'castle generate'
# writes for the given models, re-targeted at the trial cluster with SCRAM. Pass the model of every
# topic the trial reads too, so it exists in the tier.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
castle() { java -jar "${CASTLE_JAR:?set CASTLE_JAR to the path of castle.jar}" "$@"; }
log() { echo "trial-tier: $*" >&2; }

up() {
  local ns=$1 profile=$2 catalog=$3; shift 3
  local hash expires work
  hash=$(castle hash "$1" | sed 's/^sha256://' | cut -c1-12)
  expires=$(( $(date +%s) + ${CASTLE_TRIAL_TTL_SECONDS:-7200} ))
  log "creating $ns (expires $(date -u -d "@$expires" +%FT%TZ 2>/dev/null || echo "$expires"))"
  sed -e "s/__NS__/$ns/g" -e "s/__EXPIRES__/$expires/g" -e "s/__MODEL_HASH__/$hash/g" "$here/tier.yaml" | oc apply -f -
  oc wait "kafka/castle-trial" -n "$ns" --for=condition=Ready --timeout="${CASTLE_TRIAL_KAFKA_TIMEOUT:-900s}"

  work=$(mktemp -d)
  for model in "$@"; do
    castle generate "$model" --profile "$profile" --catalog "$catalog" --target strimzi --out "$work/$(basename "$model" .yaml)"
  done
  # Re-target the generated resources at the trial cluster: namespace, cluster label, SCRAM.
  find "$work" -name '*.yaml' -path '*/topics/*' -o -name '*.yaml' -path '*/users/*' | while read -r f; do
    sed -i -e "s/^\(  namespace:\).*/\1 $ns/" \
           -e "s/\(strimzi.io\/cluster:\).*/\1 castle-trial/" \
           -e "s/^\(    type:\) tls$/\1 scram-sha-512/" "$f"
    oc apply -f "$f"
  done
  oc wait kafkatopic --all -n "$ns" --for=condition=Ready --timeout=300s
  oc wait kafkauser --all -n "$ns" --for=condition=Ready --timeout=300s
  rm -rf "$work"
  log "$ns is ready"
}

run() {
  local ns=$1 plan=$2 out=$3
  mkdir -p "$out"
  # Every principal in the plan gets its Strimzi user Secret mounted at /creds/<principal>.
  local principals mounts="" volumes="" seen=" "
  principals=$(sed -n 's/.*"principal" *: *"\([^"]*\)".*/\1/p' "$plan" | sort -u)
  for p in $principals castle-trial-feeder castle-trial-nobody; do
    case "$seen" in *" $p "*) continue ;; esac
    seen+="$p "
    mounts+="        - { name: u-$p, mountPath: /creds/$p, readOnly: true }"$'\n'
    volumes+="    - name: u-$p"$'\n'"      secret: { secretName: $p }"$'\n'
  done
  awk -v m="$mounts" -v v="$volumes" -v ns="$ns" '
    /__PRINCIPAL_MOUNTS__/ { printf "%s", m; next }
    /__PRINCIPAL_VOLUMES__/ { printf "%s", v; next }
    { gsub(/__NS__/, ns); print }' "$here/harness-pod.yaml" > "$out/harness-pod.yaml"
  # A pod's volumes can't change: replace the pod of an earlier run.
  oc delete pod/castle-trial-harness -n "$ns" --ignore-not-found --wait=true
  oc apply -f "$out/harness-pod.yaml"
  oc wait pod/castle-trial-harness -n "$ns" --for=condition=Ready --timeout=300s

  oc exec -i -n "$ns" castle-trial-harness -- sh -c 'cat > /work/castle.jar' < "${CASTLE_JAR}"
  oc exec -i -n "$ns" castle-trial-harness -- sh -c 'cat > /work/plan.json' < "$plan"
  oc exec -n "$ns" castle-trial-harness -- sh -c 'cat > /work/client.properties <<PROPS
bootstrap.servers=castle-trial-kafka-bootstrap:9093
security.protocol=SASL_SSL
sasl.mechanism=SCRAM-SHA-512
ssl.truststore.type=PKCS12
ssl.truststore.location=/ca/ca.p12
ssl.truststore.password=$(cat /ca/ca.password)
PROPS'
  local rc=0
  oc exec -n "$ns" castle-trial-harness -- java -jar /work/castle.jar trial run --plan /work/plan.json \
      --client-config /work/client.properties --credentials /creds --tier "openshift/$ns" \
      ${CASTLE_TRIAL_RUN_ID:+--run-id "$CASTLE_TRIAL_RUN_ID"} \
      --out /work/measurements.json --evidence /work/evidence.json | tee "$out/trial.log" || rc=$?
  oc exec -n "$ns" castle-trial-harness -- cat /work/measurements.json > "$out/measurements.json" || true
  oc exec -n "$ns" castle-trial-harness -- cat /work/evidence.json > "$out/evidence.json" || true
  log "evidence in $out (exit $rc)"
  return "$rc"
}

down() {
  local ns=$1
  if [ "$(oc get ns "$ns" -o jsonpath='{.metadata.labels.castle\.io/trial}' 2>/dev/null)" != "true" ]; then
    log "$ns is not a Castle trial namespace; not deleting it"; return 1
  fi
  # Topics and users first, while the entity operator still runs to clear their finalizers;
  # deleting the namespace alone removes the operator first and leaves the topics stuck.
  oc delete kafkatopic,kafkauser --all -n "$ns" --wait=true --timeout=180s || true
  oc delete ns "$ns" --wait=true --timeout=300s
}

cmd=${1:-}; shift || true
case "$cmd" in
  up) up "$@" ;;
  run) run "$@" ;;
  down) down "$@" ;;
  *) sed -n '2,12p' "$0"; exit 2 ;;
esac
