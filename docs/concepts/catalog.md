# Catalog

The catalog is Castle's view of what already exists: teams, their prefixes and members, topics
and their owners, and schema subjects. The request check reads it to answer questions such as
"does this owner team exist?", "who owns the topic this consumer wants to read?" and "who may
approve for team-orders?". See [ADR 0009](../adr/0009-catalog-source.md).

## Two flows, two purposes

```
                 production truth                               baseline for promotion
  GitOps repo (KafkaTopic CRs) --+                     dev/staging cluster --+
  teams.yaml ------------------- +--> castle catalog   schema registry ------+--> castle discover
  GitLab groups / GitHub teams --+        build
  schema registry --------------+           |                                      |
                                            v                                      v
                                  catalog.json (committed)          draft model (owner, purpose,
                                            |                        classification left empty)
                                            v                                      |
                                  castle check  <------------------- merge request +
```

- **`castle catalog build`** produces the snapshot the check trusts. Run it on a schedule per
  environment and commit the result when it changes; the GitLab template's `castle-catalog` job
  does both, with `castle gitlab commit`.
- **`castle discover`** helps a team that already runs a service in dev or staging: it drafts
  the model from what the cluster shows, and the team completes and submits it. See
  [discover](discover.md).

## Configuration

`catalog-sources.yaml`, in the platform repository:

```yaml
environment: prod
topics:
  strimzi:
    paths: [gitops/prod]                 # scanned recursively for KafkaTopic resources
    ownerLabel: castle.io/owner          # default
    classificationLabel: castle.io/classification   # default
    gitlab:                              # optional: GitOps folders in other GitLab projects
      url: https://gitlab.example.internal
      tokenEnv: CATALOG_READ_TOKEN       # read_api scope
      group: kaas/services               # every project in the group and its subgroups,
      projects: [kaas/legacy-billing]    #   and/or a list; each read on its default branch
      path: gitops/prod                  # scanned recursively; projects without it are skipped
teams:
  file: teams.yaml
members:                                 # optional; choose one
  gitlab:
    url: https://gitlab.example.internal
    tokenEnv: GITLAB_TOKEN               # read_api scope
  # github:
  #   api: https://api.github.com
  #   org: my-org
  #   tokenEnv: GITHUB_TOKEN             # read:org scope
subjects:                                # optional
  registry:
    url: http://apicurio.registry.svc:8080/apis/ccompat/v7
```

Relative paths are resolved from the folder of `catalog-sources.yaml`.

`teams.yaml`:

```yaml
teams:
  - id: team-orders
    name: Orders
    prefixes: [orders.]
    group: platform/teams/orders         # GitLab group path, or GitHub team slug
    members: [olivia]                    # optional static members, merged with the forge
```

A `KafkaTopic` carries its owner as a label:

```yaml
apiVersion: kafka.strimzi.io/v1beta2
kind: KafkaTopic
metadata:
  name: orders.order-created.v1
  labels:
    strimzi.io/cluster: main
    castle.io/owner: team-orders
    castle.io/classification: internal
spec:
  topicName: orders.order-created.v1     # optional; defaults to metadata.name
  partitions: 12
  replicas: 3
```

## Break-glass

A hand-edited catalog is an emergency path for experts, not a way of working. Copy
`catalog-break-glass.example.yaml` to `catalog-break-glass.yaml` and enable it in the config:

```yaml
breakGlass:
  file: catalog-break-glass.yaml
  maxDays: 7          # the longest an override may live
```

Each override needs `id` (an incident number works well), `reason`, `approvedBy` and `expires`.
It can replace teams, add, replace or remove topics, and add subjects. The build:

- rejects an override without a reason, approver or expiry, or one that expires more than
  `maxDays` ahead;
- ignores an expired override and warns about it;
- records active overrides in `catalog.json` under `breakGlass`;
- prints `BREAK-GLASS active` on every build.

Every verdict that uses such a catalog carries a notice naming the override. Protect the file
with CODEOWNERS so only platform owners can change it, then fix the real source and delete the
override.

## Output

`catalog.json` is sorted and stable, so it only changes when the sources change. Its content
hash, which ignores `generatedAt`, is recorded in every verdict as `catalogHash`, next to the profile's `profileHash` (ADR 0014).

Warnings, such as a topic without an owner label or a team without members, are printed and
written into the snapshot's `warnings` list. They do not stop the build.
