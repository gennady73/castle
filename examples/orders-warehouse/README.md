# Example: Orders and Warehouse

The phase 1 scenario from [docs/scenarios/phase-1.md](../../docs/scenarios/phase-1.md), as files.

| File | What it is |
|---|---|
| `orders-service.asyncapi.yaml` | Orders publishes `orders.order-created.v1` |
| `warehouse-service.asyncapi.yaml` | Warehouse reads Orders' topic and publishes its own |
| `warehouse-service.base.asyncapi.yaml` | Warehouse before the change, for the diagram diff |
| `profile.yaml` | Example organization profile: level 1 by default, 3 in prod |
| `catalog.json` | Catalog snapshot: teams, members, existing topics |
| `approvals-*.json` | What a forge adapter would read from the merge request |
| `generated/strimzi/` | Output of `castle generate` for both services; the generator's golden files |

Run from the repository root after `mvn -q package`:

```sh
castle() { java -jar castle-cli/target/castle.jar "$@"; }
cd examples/orders-warehouse

castle check warehouse-service.asyncapi.yaml --profile profile.yaml --catalog catalog.json --out target/verdict.json
castle check warehouse-service.asyncapi.yaml --profile profile.yaml --catalog catalog.json --format markdown   # for an MR comment
castle approvals --verdict target/verdict.json --approvals approvals-teammate-only.json --catalog catalog.json
castle approvals --verdict target/verdict.json --approvals approvals-owner.json --catalog catalog.json
castle diagram warehouse-service.asyncapi.yaml --base warehouse-service.base.asyncapi.yaml --view decisions --catalog catalog.json --markdown
castle generate warehouse-service.asyncapi.yaml --profile profile.yaml --catalog catalog.json --out generated/strimzi
```

People in the catalog are invented.
