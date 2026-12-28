# CI variables and environment

Every `CASTLE_*` variable the GitLab template, the GitHub action and `castle.jar` read.
`ReferenceDocsTest` fails when a variable is used but not listed here, or listed but no longer used.

Secrets (tokens and passwords) are always read from the environment, never from a file in Git.
Store them as **masked** CI/CD variables; on GitLab, not **protected**, or merge request
pipelines on unprotected branches won't see them (ADR 0011).

## GitLab template

From [`integrations/gitlab/castle.gitlab-ci.yml`](../../integrations/gitlab/castle.gitlab-ci.yml).
Set the rules-related ones (`CASTLE_PLATFORM_*`) in the protected pipeline configuration, not in the
service project ([Securing the rules](../securing-the-rules.md)).

### Where Castle and its rules come from

| Variable | Default | What it does |
|---|---|---|
| `CASTLE_IMAGE` | `eclipse-temurin:21-jre` | Image the Castle jobs run in. Mirror it for air-gapped sites. |
| `CASTLE_JAR_URL` | empty | Where to download `castle.jar`. Empty uses `CASTLE_JAR` as is, for example from an image that contains it. |
| `CASTLE_JAR` | `castle.jar` | Path of `castle.jar` in the job. |
| `CASTLE_PLATFORM_PROJECT` | empty | Project that holds the profile and catalog, which developers can't push to (ADR 0014). Empty reads them from the merge request's own branch, and every report warns about it. |
| `CASTLE_PLATFORM_REF` | `main` | Branch or tag of the platform project. Pin a tag for stable verdicts. |
| `CASTLE_PLATFORM_PROFILE` | `profile.yaml` | Path of the profile in the platform project. |
| `CASTLE_PLATFORM_CATALOG` | `catalog.json` | Path of the catalog in the platform project. |
| `CASTLE_PLATFORM_REQUIRED` | `false` | `true` fails `castle-check` when `CASTLE_PLATFORM_PROJECT` is empty, unless an emergency is declared. |
| `CASTLE_PLATFORM_EMERGENCY` | empty | The reason the platform project is bypassed. Every report made meanwhile is marked Emergency and quotes it. |
| `CASTLE_GIT_IMAGE` | `alpine/git:2.49.1` | Image of the `castle-platform` job that clones the platform project. |
| `CASTLE_PROFILE` | `platform/profile.yaml` | Profile path when no platform project is set. |
| `CASTLE_CATALOG` | `platform/catalog.json` | Catalog path when no platform project is set; also the file `castle-catalog` writes. |

### The merge request check

| Variable | Default | What it does |
|---|---|---|
| `CASTLE_MODEL` | empty | The model this merge request changes. Castle's merge request jobs run only when it is set. |
| `CASTLE_ASYNCAPI_VALIDATE` | `true` | Run `castle-validate`, the official AsyncAPI CLI, on the model first. |
| `CASTLE_ASYNCAPI_IMAGE` | `node:22` | Image of `castle-validate`. Air-gapped: an image with the AsyncAPI CLI installed. |
| `CASTLE_ASYNCAPI` | `npx --yes @asyncapi/cli@6.3.1` | Command that runs the AsyncAPI CLI. Air-gapped: `asyncapi`. |
| `CASTLE_READER_MODELS` | empty | Directory of models that may read the changed model's topics, compared on the merge request's base commit and in the merge request. A removed topic needs each reading team's approval (`readers-approve-removal`). Empty means the changed model's own directory. |
| `CASTLE_GENERATED_DIR` | empty | Directory with the generated resources the merge request carries (ADR 0013); each target under `<dir>/<target>`. Empty skips `castle-generated`. |
| `CASTLE_GENERATE_TARGETS` | `strimzi` | Space-separated generator targets `castle-generated` compares. |
| `CASTLE_GITLAB_TOKEN` | none | Project access token, `api` scope, Developer role. Used for notes, approvals, the gate, the sweep and issues. Masked. |
| `CASTLE_SWEEP` | none | `true` in a pipeline schedule runs `castle gitlab sweep`, which retries gate jobs that would now pass. |

### Catalog

| Variable | Default | What it does |
|---|---|---|
| `CASTLE_CATALOG_SOURCES` | `platform/catalog-sources.yaml` | The [catalog sources](config-files.md#catalog-sourcesyaml) `castle-catalog` builds from. |
| `CASTLE_CATALOG_REFRESH` | none | `true` (from a schedule or trigger) runs `castle-catalog`, which rebuilds the catalog and commits it when it changed. |
| `CASTLE_CATALOG_TOKEN` | none | Token `castle-catalog` commits the catalog with: `api` scope and a role that may push to the default branch. Masked. |
| `CASTLE_CATALOG_PROJECT` | empty | Set in service projects: the project whose `castle-catalog` is triggered after every merge. |

### Topology views

| Variable | Default | What it does |
|---|---|---|
| `CASTLE_TOPOLOGY` | `true` | `castle-topology` publishes the change's topology to the profile's `diagram.publish` entries with scope `change`. `false` skips it. |
| `CASTLE_TOPOLOGY_MODELS` | empty | Directory of models whose topology `castle-topology-catalog` publishes after a merge, to the `catalog` scope entries. Empty skips it. |

### Periodic controls (level 5)

| Variable | Default | What it does |
|---|---|---|
| `CASTLE_ISSUES` | `gitlab` | Where recertification and scan issues live: `gitlab` or `jira`. |
| `CASTLE_RECERTIFY` | none | `true` in a schedule runs `castle-recertify`: one issue per owning team, listing grants to confirm. |
| `CASTLE_RECERTIFY_GITOPS` | none | Folder of KafkaUser files the recertification reads. |
| `CASTLE_SCAN` | none | `true` in a schedule runs the no-drift scan (and the unused scan if enabled). Read-only towards the cluster. |
| `CASTLE_SCAN_GITOPS` | none | GitOps folders the scan compares the cluster against. |
| `CASTLE_SCAN_NAME` | `$CI_ENVIRONMENT_NAME` | Name of the scanned cluster in issue titles. Falls back to the bootstrap address. |
| `CASTLE_SCAN_IGNORE` | `__,_,strimzi-,strimzi.` | Comma-separated topic prefixes no-drift skips. |
| `CASTLE_SCAN_UNUSED` | none | `true` also runs `castle-unused` (dev and test): topics with no recent writes and no active consumer. A warning only. |
| `CASTLE_UNUSED_DAYS` | `30` | How many days without writes count as unused. |
| `CASTLE_PROD_CATALOG` | none | Production catalog, so a topic still used in prod is not reported as unused. |
| `CASTLE_KAFKA_BOOTSTRAP` | none | Bootstrap servers for the Kafka Admin API. |
| `CASTLE_KAFKA_CONFIG` | none | File-type variable with the admin client's security properties. Read-only rights: Describe on topics and groups, DescribeConfigs, Describe on the cluster. |

### Jira

| Variable | Default | What it does |
|---|---|---|
| `CASTLE_JIRA_REQUESTS` | none | `true` mirrors each merge request onto the Jira issue named in its title or branch (ADR 0016). |

The Jira connection itself is set with the environment variables below.

## Read by `castle.jar`

| Variable | Read by | What it does |
|---|---|---|
| `CASTLE_GITLAB_TOKEN` | `castle gitlab ...`, `mr-note` publisher | GitLab token (see above). The publisher's `token-env` setting can name another variable. |
| `CASTLE_REGISTRY_USER` | `castle check` (schema-compatible), registration Job | Schema registry user, if the registry needs one. In the generated Job it comes from `generators.registry.authSecret`. |
| `CASTLE_REGISTRY_PASSWORD` | same | Schema registry password. |
| `CASTLE_REGISTRY_URL` | registration Job | Set by the generator from `generators.registry.url`; not set by hand. |
| `CASTLE_CONFLUENCE_URL` | `confluence` publisher | Confluence site, when the publish entry has no `url`. |
| `CASTLE_CONFLUENCE_USER` | `confluence` publisher | Atlassian account email. |
| `CASTLE_CONFLUENCE_TOKEN` | `confluence` publisher | Atlassian API token. Masked. |
| `CASTLE_TRIAL_TIER` | `castle trial run` | Name of the trial tier recorded in the evidence, when `--tier` is not given. Default: the bootstrap address. |
| `CASTLE_JIRA_URL` | `castle jira ...` | Jira site. |
| `CASTLE_JIRA_PROJECT` | `castle jira ...` | Jira project key. |
| `CASTLE_JIRA_USER` | `castle jira ...` | Atlassian account email. |
| `CASTLE_JIRA_TOKEN` | `castle jira ...` | Atlassian API token (the Confluence one may be reused). Masked. |

The image command of the Confluence publisher runs without any `CASTLE_*` variable, `CI_JOB_*`
variable or variable named like a token, secret, password or key in its environment.

## GitHub action inputs

From [`integrations/github/action.yml`](../../integrations/github/action.yml). Generated; do not edit
between the markers.

<!-- github-inputs:start -->
| Input | Default | Description |
|---|---|---|
| `model` | required | The model this pull request changes (AsyncAPI 3 with x-castle extensions). |
| `profile` | `platform/profile.yaml` | Organization profile. |
| `catalog` | `platform/catalog.json` | Catalog snapshot. |
| `platform-repository` | empty | Repository (owner/name) that holds the profile and catalog, which pull request authors can't push to (ADR 0014). When set, profile and catalog are paths in it, read at platform-ref, and the pull request's own copies are ignored. Empty reads them from the pull request's checkout. |
| `platform-ref` | `main` | Branch or tag of platform-repository. |
| `platform-token` | `${{ github.token }}` | Token that can read platform-repository (the default token reads only this repository). |
| `platform-required` | `false` | "true" fails the check when platform-repository is empty, unless platform-emergency is set (ADR 0014). Set it in the required workflow once the platform repository exists. |
| `platform-emergency` | empty | The reason the platform repository is bypassed, when it can't be reached. The check then runs on the pull request's own rules and says why, so the change can be reviewed afterwards. |
| `jar-url` | empty | Where to download castle.jar. Leave empty when castle.jar is already at jar-path. |
| `jar-path` | `castle.jar` | Path of castle.jar. |
| `java-version` | `21` | Java runtime for Castle (21 or later). |
| `asyncapi-validate` | `true` | Validate the model with the official AsyncAPI CLI first ("true" or "false"). |
| `asyncapi-cli-version` | `6.3.1` | Version of @asyncapi/cli used for validation. |
| `generated-dir` | empty | Directory with the generated resources the pull request carries (ADR 0013); each target under <dir>/<target>. Empty skips the check. |
| `generate-targets` | `strimzi` | Space-separated generator targets to compare. |
| `reader-models` | empty | Directory of the services' models, read on the pull request's base commit and in its checkout, to find who still reads a topic the change removes (readers-approve-removal). Empty means the model's own directory. |
| `comment` | `true` | Post and update the report and approvals comments ("true" or "false"). |
| `token` | `${{ github.token }}` | Token that can read pull requests and write issue comments. |
<!-- github-inputs:end -->
