# Castle on GitLab Free

The approval gate for GitLab Free, as decided in [ADR 0011](../../docs/adr/0011-gitlab-free-approval-gate.md).
GitLab Free records approvals but does not enforce approval rules, so Castle reads them through
the API and decides with its own rules.

## How it works

1. **`castle-validate`** runs the official AsyncAPI CLI on the model, so the file is checked
   against the AsyncAPI spec itself (turn off with `CASTLE_ASYNCAPI_VALIDATE: "false"`; for
   air-gapped runners set `CASTLE_ASYNCAPI_IMAGE` to an image with the CLI and
   `CASTLE_ASYNCAPI: asyncapi`). The job keeps npm's cache and its home directory under
   `$CI_PROJECT_DIR/.castle-home`, so it also runs on OpenShift runners, which start jobs with a
   random user ID and `HOME=/`.
1. **`castle-check`** runs on every merge request pipeline. It checks the model, writes
   `castle/verdict.json`, and posts the Markdown report as a note on the merge request. Later
   runs update the same note.
2. **`castle-approvals`** reads who approved the merge request with GitLab's Approve button and
   decides with Castle's rules: the requester never counts, each required team must approve,
   and approvals given before the latest commit are ignored. It updates an approvals note. The
   job fails while approvals are missing, which fails the pipeline.
3. **"Pipelines must succeed"** (a Free merge check) then blocks the merge.
4. **`castle-sweep`** runs from a pipeline schedule, every 5 minutes for example. For each open
   merge request whose gate job failed, it re-evaluates the approvals and retries the gate job
   only when they are now enough. Nobody has to click Retry, and no server is needed.

## Setup

1. **Get castle.jar from somewhere developers can't change.** Either build an image with
   `castle.jar` in it and set `CASTLE_IMAGE`, or host the jar and set `CASTLE_JAR_URL`. There is
   no published Castle release yet; until there is, build it with `mvn -q package`
   (`castle-cli/target/castle.jar`).
2. **Keep the pipeline configuration out of the merge request's reach.** A merge request
   pipeline runs the `.gitlab-ci.yml` from the merge request's own branch, so any Developer
   could replace `castle-approvals` with `echo` and merge without approvals (found in the
   sandbox test). Put the configuration in a separate project that Developers can read but not
   push to, such as `platform/castle-pipelines`, and point the service project at it in
   **Settings > CI/CD > General pipelines > CI/CD configuration file**, for example
   `warehouse-service.yml@platform/castle-pipelines`. This setting is in every tier. That file
   includes `castle.gitlab-ci.yml` and sets the variables below; it may `include` the
   service's own jobs, but jobs defined in the file itself win over included ones.
3. **Keep the rules out of the merge request's reach too** (ADR 0014). Put `profile.yaml` and
   `catalog.json` in a platform project that Developers can read but not push to (it can be the
   same project as step 2) and set `CASTLE_PLATFORM_PROJECT`, for example
   `platform/castle-platform`, and `CASTLE_PLATFORM_REF`. The `castle-platform` job clones it
   with the job token, so add the service project to the platform project's allowlist in
   **Settings > CI/CD > Job token permissions**. `CASTLE_PLATFORM_PROFILE` and
   `CASTLE_PLATFORM_CATALOG` are the paths in that project. If you override a Castle job's
   `needs`, keep `castle-platform` in it. Without `CASTLE_PLATFORM_PROJECT`, Castle reads
   `CASTLE_PROFILE` and `CASTLE_CATALOG` from the merge request's branch and its report warns
   that the merge request can change its own rules. Once the platform project is in place, set
   `CASTLE_PLATFORM_REQUIRED: "true"` so that case fails instead; `CASTLE_PLATFORM_EMERGENCY` is
   the declared exception for when the platform project is down. See [Securing the rules](../../docs/securing-the-rules.md)
   for the emergency fallback and the remaining risks.
4. **Set the variables** `CASTLE_MODEL` and `CASTLE_JAR_URL` or `CASTLE_IMAGE`.
5. **Create a project access token** with the `api` scope and the Developer role (the sweep
   retries jobs). Store it as a **masked** CI/CD variable named `CASTLE_GITLAB_TOKEN`. Do not
   make it protected: GitLab passes protected variables only to pipelines on protected
   branches, and merge request branches usually aren't, so every Castle job would fail with
   "No GitLab token". Because the variable is not protected, any job in the pipeline can read
   it, which is one more reason for step 2.
6. In **Settings > Merge requests**, turn on **Pipelines must succeed**.
   A merge request that changes no Castle model (only docs, for example) still gets a
   pipeline when `CASTLE_MODEL` is empty: the `castle-no-model` job runs and passes, so this
   check doesn't block it for lack of a pipeline.
7. **Let the people who merge actually merge.** If `main` is protected with "Allowed to merge:
   Maintainers", Developers who wrote the change can't merge it even when Castle passes.
   Decide who merges; Castle doesn't change that.
8. In **Build > Pipeline schedules**, add a schedule on the default branch with the variable
   `CASTLE_SWEEP=true`, for example `*/5 * * * *`. GitLab starts scheduled pipelines on its
   own timer, so in practice the sweep runs about every 10 minutes on a default install.

## Generated resources

Set `CASTLE_GENERATED_DIR` (for example `gitops/prod`) and `CASTLE_GENERATE_TARGETS` (for
example `strimzi registry`) and the `castle-generated` job fails when the files the merge
request carries under `<dir>/<target>` differ from what `castle generate` produces (ADR 0013).
It also fails when a file the model generated on the merge request's base commit is still there
although the model no longer generates it, such as the `KafkaTopic` of a removed channel. Delete
that file in the same merge request, or the topic stays on the cluster. The job reads the base
version through the API with `CASTLE_GITLAB_TOKEN`, and fails when it can't.

## Removing a topic other teams read

`castle-check` reads the model and every model under `CASTLE_READER_MODELS` (default: the
model's own directory) as they are on the merge request's base commit, plus the models in the
merge request itself. When the change removes a topic another service still reads,
`readers-approve-removal` asks for one approval from each reading team, at every level, through
the same `castle-approvals` gate as any other approval. A reading team with no members, or one
missing from the catalog, is handed to the team behind `human:platform` in the profile's
`roles`; set it, for example `human:platform: team:platform-team`, or such a removal can't be
approved. If the base can't be read, the report says removals were not checked.

The same models tell `castle-check` who reads a topic whose partition count goes up. From level 3,
`readers-approve-partitions` asks each of those teams, because keys move to other partitions. A
lower count fails the check at every level.

## Keeping the catalog current

`castle-catalog` rebuilds `catalog.json` from `catalog-sources.yaml` and commits it when its
content changed. Run it in the project that holds the catalog sources:

1. Create a project access token with the `api` scope and a role that may push to the default
   branch, and store it as a masked CI/CD variable named `CASTLE_CATALOG_TOKEN`. Make it
   protected: the job only runs on the default branch.
2. Add a schedule on the default branch with `CASTLE_CATALOG_REFRESH=true`, for example hourly.
3. Optionally, set `CASTLE_CATALOG_PROJECT` in each service project to the catalog's project.
   `castle-catalog-refresh` then starts `castle-catalog` there after every merge, so new topics
   reach the catalog within minutes.

When each service project carries its own generated `KafkaTopic` files (ADR 0013), list them
in the sources with `topics.strimzi.gitlab` (a group or a list of projects and the GitOps
folder); see [the catalog](../../docs/concepts/catalog.md). The token named by its `tokenEnv`
needs `read_api` on those projects.

## Access recertification

The level 5 control `access-recertified` runs as `castle-recertify` from a schedule, for example
weekly, with `CASTLE_RECERTIFY=true` and `CASTLE_RECERTIFY_GITOPS` set to the GitOps folders that
hold the `KafkaUser` resources. Each team whose topics other teams use gets one issue, labelled
`castle-recertify` and the team id, with a checkbox per grant. The owner ticks the grants to keep
and closes the issue, and the closed issue is the evidence. The next issue opens when the
team's period has passed since then. An issue open longer than the period is labelled
`castle-overdue`, with one note. Castle revokes nothing; removing a grant is a change to the model
that requests it. Preview a round with `castle recertify` or `castle gitlab recertify --dry-run`.

To keep these issues, and the drift and unused reports below, in Jira instead, set
`CASTLE_ISSUES=jira` with `CASTLE_JIRA_URL` (such as `https://example.atlassian.net`),
`CASTLE_JIRA_PROJECT` (the project key), `CASTLE_JIRA_USER` (the account email) and a masked
`CASTLE_JIRA_TOKEN` (an Atlassian API token). Grants become action items to tick, and moving the
issue to Done is the evidence. See [ADR 0016](../../docs/adr/0016-atlassian-cloud.md).

With `CASTLE_JIRA_REQUESTS=true` and the same Jira variables, a developer's Jira request follows
its merge request: put the issue key (such as `KAAS-12`) in the MR title or branch name.
`castle-jira-request` keeps one Castle comment on the issue with the check or approvals report and
moves it to In Progress or In Review; `castle-jira-done` moves it to Done after the merge. Map the
stages to your own status names under `jira.statuses` in the profile.

## Drift and unused topics

Two scheduled scans read the cluster through the Kafka Admin API and change nothing on it. Turn
them on with a schedule that sets `CASTLE_SCAN=true`, `CASTLE_KAFKA_BOOTSTRAP`,
`CASTLE_SCAN_GITOPS` (the GitOps folders of that cluster), and `CASTLE_KAFKA_CONFIG`, a File-type
variable with the admin client's security properties. A principal with read-only rights is enough:
Describe on topics and groups, DescribeConfigs, and Describe on the cluster to list ACLs.

- `castle-no-drift` (level 5) lists topics and ALLOW ACLs on the cluster that no `KafkaTopic` or
  `KafkaUser` in Git declares. Argo CD already reports managed resources that drifted; this finds
  what was created around it.
- `castle-unused` (set `CASTLE_SCAN_UNUSED=true`, for dev and test) lists topics with no write for
  `CASTLE_UNUSED_DAYS` (default 30) and no active consumer, which `CASTLE_PROD_CATALOG` doesn't
  have. A channel used rarely by design sets `x-castle-activity: { expectedEvery: P1Y }`. It is a
  warning only; cleanup is a merge request that removes the channel.

Each keeps one issue up to date (labels `castle-no-drift`, `castle-unused`), and opens none while
there is nothing to report.

## Topology views

`castle-topology` publishes the change in context: the services and topics it touches grouped by
owning team, with principals, groups and rates, and what the merge request adds or removes
(ADR 0015). It reads the model before the change from the merge request's base commit with
`CASTLE_GITLAB_TOKEN`. Where it goes is set in the profile, under `diagram.publish`:

```yaml
diagram:
  publish:
    - { to: mr-note, scope: change, view: decisions }          # the "topology" note on the MR
    - { to: file, scope: catalog, format: json, path: public/topology.json }
```

Without entries for scope `change` the job publishes nothing. `CASTLE_TOPOLOGY: "false"` skips it.

`castle-topology-catalog` runs after a merge to the default branch when `CASTLE_TOPOLOGY_MODELS`
names a directory of models, and publishes the whole catalog to the `catalog` targets. Publishers
are plug-ins found on the class path, so a target such as a Confluence page comes from a
publisher jar next to `castle.jar`; `castle topology --publish` lists the known ones when an
entry names an unknown publisher. Secrets for a publisher come from CI/CD variables, never from
the profile.

## What approvers see

- Castle updates two notes on the merge request: the check report and the approvals state.
  The sweep also updates the approvals note.
- After a new push, GitLab Free keeps earlier approvals, but Castle ignores any approval given
  before the push. GitLab refuses a second Approve from the same person (HTTP 401) until they
  revoke the first one, so approvers click **Revoke approval**, then **Approve**.
- The push time comes from the merge request's diff versions, which GitLab sets. The commit's
  own date isn't trusted, because whoever makes a commit can backdate it (found in the
  sandbox test).
- If the check can't run, for example on invalid YAML, the check note shows the error and links to
  the job log, and the approvals note shows BLOCKED.

## Limits

- One model per merge request for now.
- The sweep reads `castle/verdict.json` from the check job's artifacts; keep the artifact for
  as long as merge requests stay open.
- Run Castle from a trusted image or jar URL. Never run code from the merge request itself.
- Step 2 narrows, but does not close, what a Developer can do: the service's own included jobs
  still run in the same pipeline and can read `CASTLE_GITLAB_TOKEN`. That token has the
  Developer role, the same as the person; it can't approve on anyone's behalf, since Castle
  only counts catalog team members.
- Paid editions (Premium, Ultimate) have native approval rules. Supporting them is a later,
  compatibility-only stage; nothing here depends on them.
