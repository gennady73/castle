# Castle on GitLab Free

The approval gate for GitLab Free, as decided in [ADR 0011](../../docs/adr/0011-gitlab-free-approval-gate.md).
GitLab Free records approvals but does not enforce approval rules, so Castle reads them through
the API and decides with its own rules.

## How it works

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

1. Include `castle.gitlab-ci.yml` and set `CASTLE_MODEL`, `CASTLE_PROFILE`, `CASTLE_CATALOG`,
   and `CASTLE_JAR_URL` (or put `castle.jar` in the image).
2. Create a project access token with the `api` scope and the Developer role (the sweep retries
   jobs). Store it as a masked, protected CI/CD variable named `CASTLE_GITLAB_TOKEN`.
3. In **Settings > Merge requests**, turn on **Pipelines must succeed**.
4. In **Build > Pipeline schedules**, add a schedule on the default branch with the variable
   `CASTLE_SWEEP=true`, for example `*/5 * * * *`.

## Limits

- One model per merge request for now.
- The sweep reads `castle/verdict.json` from the check job's artifacts; keep the artifact for
  as long as merge requests stay open.
- Run Castle from a trusted image. Never run code from the merge request itself.
- Paid editions (Premium, Ultimate) have native approval rules. Supporting them is a later,
  compatibility-only stage; nothing here depends on them.
