# Securing the rules

Castle checks each merge request against a profile and a catalog. If the merge request can
change those files, it can change the rules it is checked against. [ADR 0014](adr/0014-rules-from-the-platform-project.md)
closes that gap by fetching them from a platform project. This page lists what can still go
wrong and what to do about it. The GitLab steps are in [Castle on GitLab Free](../integrations/gitlab/README.md#setup).

Each check report names the rules it used: the profile and catalog hashes, and on GitLab the
platform project, ref and commit they came from. Approvers should glance at that line.

## 1. Without a platform project, Castle checks against the merge request's own rules

Leaving `CASTLE_PLATFORM_PROJECT` empty is allowed on purpose. It is how a team starts with
Castle before a platform project exists, and it is the **emergency fallback** when the platform
project can't be reached and changes still have to ship.

In that mode the merge request can edit `profile.yaml` and `catalog.json` and pass its own check,
so every report carries a warning saying so.

**Mitigation**

- Once the platform project exists, set `CASTLE_PLATFORM_REQUIRED: "true"` in the protected
  pipeline configuration (on GitHub, `platform-required: "true"` in the required workflow).
  `castle-check` then fails when `CASTLE_PLATFORM_PROJECT` is empty, so the fallback can't be
  turned on by accident or by a merge request.
- Treat the fallback as a break-glass switch, not a setting. To use it, clear
  `CASTLE_PLATFORM_PROJECT` and set `CASTLE_PLATFORM_EMERGENCY` to the reason, for example an
  incident number (on GitHub, `platform-emergency`). Do it only for the service project that is
  blocked, and set both back when the platform project is reachable again. Every report made
  meanwhile is marked **Emergency** and quotes the reason.
- While it is cleared, ask for a platform team approval on every merge request that touches
  `platform/` in the service project, for example with CODEOWNERS.
- After the emergency, review the merged changes against the platform rules. Each verdict's
  `profileHash` shows whether the rules differed.

## 2. A developer can point Castle at other rules

Whoever can set CI/CD variables or edit the pipeline configuration can change
`CASTLE_PLATFORM_PROJECT` or `CASTLE_PLATFORM_REF` and point Castle at a fork or a branch with
looser rules.

> **Warning:** changing where Castle reads its rules from is a change to the organization's
> controls. A developer who does it takes that risk on themselves, and the check report shows
> the project, ref and commit the rules came from, so reviewers can see it.

**Mitigation**

- Keep the pipeline configuration in a project developers can't push to (GitLab setup step 2),
  and set the platform variables there, not in the service project.
- Give only Maintainers the right to change CI/CD variables in service projects.
- Approvers check the "Rules from" line of the report. Anything other than the platform project
  and its agreed ref needs an explanation.

## 3. On GitHub, the workflow runs from the pull request's branch

A `pull_request` workflow comes from the pull request itself, so the pull request can drop the
`platform-repository` input.

**Mitigation:** require the Castle workflow with an organization ruleset, so the pull request
can't change it, and give `platform-token` read access to the platform repository only.

## 4. A branch as the ref means verdicts can change

With `CASTLE_PLATFORM_REF` set to a branch, a rule change in the platform project applies to every
service on its next pipeline. The same merge request can pass today and fail tomorrow.

**Mitigation:** teams that need stable verdicts pin a tag and move to a new tag on purpose. The
hashes in each verdict show which rules applied.

## 5. The platform project is a single point of failure

If the platform project is unreachable, or a service project is missing from its job token
allowlist, every Castle job in that service stops. That is deliberate: Castle refuses to check
against the wrong rules rather than pass silently.

**Mitigation:** add the allowlist step to onboarding, keep the platform project's availability
in the same tier as GitLab itself, and use the emergency fallback in section 1 when it is down.

## 6. The rules are only as safe as the platform project

Anyone who can push to the platform project can loosen the rules for every team.

**Mitigation:** protect its default branch, require the platform team in CODEOWNERS, and run
Castle's own approval gate on it.

## 7. A job that lost its dependency on `castle-platform`

A Castle job whose `needs` is overridden without `castle-platform` would otherwise read the
merge request's files.

**Mitigation:** already built in. A Castle job that finds no rules fetched in its own pipeline
stops with an error. Keep `castle-platform` in `needs` when you override it.
