# Running Castle in CI

Castle and CI meet in two separate ways. Keep them apart.

## 1. Castle's own CI

The build of this repository lives where GitHub requires it:
[`.github/workflows/build.yml`](../.github/workflows/build.yml). It runs `mvn -B verify` and the
Orders and Warehouse example on JDK 21 and JDK 25, and posts the Markdown check report and the
diagram to the job summary. A GitLab mirror would add a `.gitlab-ci.yml` at the root next to it.

Workflow files can only be created or changed by a maintainer pushing as themselves. Automation
that opens pull requests here does not have that permission, so workflow changes are prepared
as a file and committed by a maintainer.

## 2. Castle in your organization's CI

This is a product feature. All logic lives in the CLI, so any forge only has to call it:

```sh
# On every merge request, on a trusted runner. Never run code from the merge request itself.
castle check model.asyncapi.yaml --profile profile.yaml --catalog catalog.json \
  --out verdict.json --format markdown > report.md
# exit 0 PASS, 1 FAIL, 3 NEEDS_APPROVAL (set the status to pending, not failed), 2 bad input

# Before merge, with who approved the merge request:
castle approvals --verdict verdict.json --approvals approvals.json --catalog catalog.json
# exit 0 MERGEABLE, 3 WAITING, 1 BLOCKED (failed check, or approvals for another model hash)

# Optional: the diagram for the MR comment
castle diagram model.asyncapi.yaml --base base.asyncapi.yaml --view decisions --markdown

# Optional: the change in context, with the services around it and the approval state (ADR 0015)
castle approvals --verdict verdict.json --approvals approvals.json --catalog catalog.json --format json > approvals-result.json
castle topology services/ --base base-services/ --catalog catalog.json \
  --approvals-result approvals-result.json --view decisions --markdown

# Optional: the whole catalog as JSON, for other tools to draw (--format mermaid for a picture)
castle topology services/ --catalog catalog.json --catalog-topics --format json --out topology.json

# Or publish to the targets the profile names under diagram.publish (MR note, file, plug-ins)
castle topology model.asyncapi.yaml --base base/ --catalog catalog.json --profile profile.yaml --publish --scope change
```

Fetch the profile and catalog from a project the merge request can't change, not from its own
branch. See [Securing the rules](securing-the-rules.md).

### Schema compatibility

When the profile names a registry (`registry.url`, the Confluent-compatible API root that CI can
reach), `castle check` asks it whether each new value schema would be accepted, under the rule
set in the registry. It only reads: `POST /compatibility/subjects/<topic>-value/versions/latest`
stores nothing. Credentials come from `CASTLE_REGISTRY_USER` and `CASTLE_REGISTRY_PASSWORD`
(masked CI variables). `--registry-url` overrides the profile, and `--offline` skips the call.

The control belongs to level 2, but it also runs below it whenever CI reaches a registry,
because an incompatible schema would make the registration Job fail after the merge at any level.
Below level 2 an incompatible schema fails the check; an unreachable registry is only a notice.

Apicurio answers a subject it doesn't have with "compatible" where Confluent answers 404, so
Castle then looks up the subject's versions to report it as new. Tested against Apicurio Registry
3.4 on OpenShift: a new subject, a compatible change, an incompatible one (with Apicurio's reason
in the finding), `--offline`, and an unreachable registry. Apicurio before 3.4, including the Red
Hat build 3.3, answers an incompatible schema without a reason even with `verbose=true`; for a URL
ending in `/apis/ccompat/v7` Castle then gets the reasons from a dry run on Apicurio's own API
(`/apis/registry/v3/groups/default/artifacts/<subject>/versions?dryRun=true`), which stores nothing.
Found with Red Hat build 3.3.4 in the GitLab end-to-end rerun.

If the registry gives no answer, the check fails from level 3 and adds a notice below it. The
same rule covers missing `x-castle-rates` for `throughput-budget`.

`approvals.json` is what the forge adapter reads from the merge request:

```json
{ "requester": "login", "modelHash": "sha256:...", "approvers": ["login", "login"] }
```

### Per-forge templates

Thin templates ship with the forge adapters, not in Castle's own CI folder:

| Path | Contents | Status |
|---|---|---|
| `integrations/github/` | Composite action: check, report comment, approvals gate on every review ([README](../integrations/github/README.md)) | Available |
| `integrations/gitlab/` | CI include: check, MR note, approval gate and scheduled sweep for GitLab Free ([README](../integrations/gitlab/README.md), ADR 0011) | Available |

The templates hold no rules. Changing governance means changing the profile, not a template.
