# 0011. GitLab Free approval gate: API, Castle's own logic, and a scheduled sweep

Status: Accepted, 2026-12-09

## Context

Castle decides which approvals a merge request needs (ADR 0005, the approval evaluator). The
forge has to stop a merge until those approvals exist, and check again after someone approves.
GitLab Free records approvals (the Approve button and the approvals API) but does not enforce
approval rules; enforced rules and external status checks are paid features. Phase 1 has no
server (ADR 0002), so nothing can receive an "approved" webhook.

Options were: a scheduled sweep that retries the gate job, a manual retry by the approver, a
webhook receiver, or a bot that alone may merge.

## Decision

1. **Target GitLab Free.** The adapter uses only API calls that Free offers: merge request,
   approvals, commits, pipelines, jobs, artifacts, notes and job retry.
2. **Castle's own logic decides.** A `castle-approvals` job (`castle gitlab gate`) reads the
   approvals through the API and evaluates them with Castle's rules: the requester never
   counts, required teams must approve, and approvals given before the head commit are stale.
   The job fails while approvals are missing; "Pipelines must succeed" blocks the merge.
3. **A scheduled sweep re-runs the gate.** `castle gitlab sweep` runs from a pipeline schedule,
   re-evaluates merge requests whose gate failed, and retries the gate job only when it would
   now pass. A manual retry still works.
4. **Paid editions later, for compatibility only.** Premium or Ultimate approval rules may be
   supported in a much later stage. Nothing built now depends on them, and the adapter keeps
   the gate behind Castle's own evaluation so a native-rules mode can be added beside it.
5. **Reports as notes.** Castle posts the check report and the approvals state as merge request
   notes, marked so later runs update them instead of adding new ones.

## Consequences

- No server in phase 1, and no habit for approvers to learn beyond the Approve button.
- The gate can lag an approval by up to the schedule interval, typically 5 minutes.
- A project access token with the `api` scope and Developer role is needed, stored as a masked
  CI/CD variable.
- GitLab Free cannot reset approvals on push, so Castle treats approvals older than the head
  commit as stale itself.
- GitHub needs none of this: review events trigger the workflow and required status checks are
  free. Its adapter is separate work.

## Amendment, 2026-12-10: findings from the sandbox test

A live test on GitLab CE 19.5 (OpenShift sandbox) confirmed the design: teammate-only
approvals wait, the owner's approval lets the sweep retry the gate, a new push makes old
approvals stale, and the requester's own approval never counts. It also found two ways round
the gate and some setup errors. Changes:

1. **Stale approvals use the push time, not the commit date.** A commit's `committed_date` is
   set by whoever makes the commit, so a backdated commit kept an old approval valid. Castle
   now takes the later of the commit date and the `created_at` of the merge request diff
   version for the head commit, which GitLab sets on push.
2. **The pipeline configuration must live outside the merge request's reach.** A merge request
   pipeline runs the branch's own `.gitlab-ci.yml`, so a Developer could replace the gate job
   with `echo`. Projects point **CI/CD configuration file** at a file in a platform project
   Developers can't push to (available in every tier). Pipeline execution policies would close
   this fully, but they are an Ultimate feature, so they belong to the later paid-editions stage.
3. **The token is masked, not protected.** Protected variables never reach merge request
   pipelines on unprotected branches, so every Castle job failed with "No GitLab token".
4. **Smaller fixes:** the sweep updates the approvals note and says which team it waits for;
   the stale-approval message tells approvers to revoke and approve again (GitLab refuses a
   second approval); a check that can't run posts an error note and marks the approvals note
   BLOCKED instead of leaving an empty report and an old MERGEABLE.
5. **Lag:** a `*/5` schedule ran about every 10 minutes, because GitLab starts scheduled
   pipelines on its own timer. The consequence above ("up to the schedule interval") means
   that timer, not the cron line.
