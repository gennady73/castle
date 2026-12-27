# Castle on GitHub

A composite action that checks the model, comments the report on the pull request, and fails
until Castle's required approvals are given. Reviews trigger the workflow again, so no sweep is
needed (compare [GitLab Free](../gitlab/README.md)).

## Workflow

In the repository that holds the models, add `.github/workflows/castle.yml`:

```yaml
name: castle
on:
  pull_request:
  pull_request_review:
    types: [submitted, dismissed]

permissions:
  contents: read
  pull-requests: write   # the report and approvals comments

jobs:
  castle:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: gennady73/castle/integrations/github@main
        with:
          model: services/warehouse-service.asyncapi.yaml
          jar-url: https://example.com/castle/castle.jar   # until Castle publishes releases
```

Keep the rules out of the pull request's reach (ADR 0014): put `profile.yaml` and
`catalog.json` in a repository that pull request authors can't push to and set
`platform-repository` (with `platform-ref`, and `platform-token` when that repository is
private). `profile` and `catalog` are then paths in that repository. Without it, the action reads
them from the pull request's checkout and warns that the pull request can change its own rules. Once the
platform repository is in place, set `platform-required: "true"` so that case fails instead;
`platform-emergency` (the reason) is the declared exception for when it is unavailable. See
[Securing the rules](../../docs/securing-the-rules.md).

Then, in the branch protection rule or ruleset for the default branch, require the status
check **castle**.

The action first validates the model with the official AsyncAPI CLI (`npx @asyncapi/cli`);
set `asyncapi-validate: "false"` to skip it.

Set `generated-dir` (for example `gitops/prod`) and `generate-targets` (for example
`strimzi registry`) to fail the check when the generated files the pull request carries are out
of date (ADR 0013), or when a file the model generated on the base commit is left behind after
the model stopped generating it.

A topic the pull request removes while another service still reads it needs that reading
team's approval (`readers-approve-removal`). The action reads the model and the models under
`reader-models` (default: the model's own directory) on the pull request's base commit, and the
pull request's own models. A reading team that can't approve goes to the profile's
`human:platform` role. From level 3, raising the partitions of a topic other services read needs
the same approval (`readers-approve-partitions`); a lower count fails the check at every level.

## What decides

- The requester never counts, and each team Castle requires must approve (from the verdict).
- Only a reviewer's latest decision counts. A later "changes requested" or a dismissal
  withdraws an approval.
- An approval of an earlier commit is ignored, so a push needs fresh approvals.
- GitHub's own required reviewers can stay on; Castle's gate adds the team rules on top.

## Limits

- One model per pull request for now.
- Pull requests from forks get a read-only token on `pull_request_review`, so comments fail.
  Set `comment: "false"` there, or keep model changes on branches of the same repository.
- Required status checks on private repositories need a paid GitHub plan; on public
  repositories they are free.
- A `pull_request` workflow runs the workflow file from the pull request's branch, so its author
  can edit it. Require the workflow through an organization ruleset to close that.
- Run Castle from a trusted jar. Never build it from the pull request being checked.
