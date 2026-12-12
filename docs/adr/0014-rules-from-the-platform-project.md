# 0014. The check reads its rules from the platform project, not the merge request

Status: Accepted, 2026-12-12 (proposed 2026-12-11).

## Context

The sandbox end-to-end run showed that `castle-check` read `platform/profile.yaml` and
`platform/catalog.json` from the merge request's own branch. A merge request could therefore lower
`default`, drop a `raise_if` rule or a limit, and pass its own check. The approval gate reads the
same catalog, so a merge request could also add its author to the owning team and then count as
that team's approver. Keeping the pipeline configuration out of reach (GitLab setup step 2) does
not help, because the files themselves come from the checkout.

Options were: fetch the rules from a separate platform project; read them from the target
branch and require platform approval for any change to them; or pin their hashes in the
protected pipeline configuration.

## Decision

1. **Profile and catalog live in a platform project that service developers can read but not
   push to.** ADR 0009 already puts `teams.yaml` and the catalog build there.
2. **CI fetches them at a fixed branch or tag.** On GitLab, the `castle-platform` job clones
   `CASTLE_PLATFORM_PROJECT` at `CASTLE_PLATFORM_REF` with the job token and passes the two files
   to the other Castle jobs as artifacts, together with the pipeline id. A Castle job that finds
   no files from its own pipeline stops instead of reading the merge request's copies. On GitHub,
   the action checks out `platform-repository` at `platform-ref`.
3. **Every verdict records `profileHash` next to `catalogHash`,** and the check report shows both,
   so reviewers can see which rules a verdict was made under.
4. **Without a platform project, Castle still runs but warns** on the merge request that it can
   change its own rules. This keeps adoption simple and serves as the emergency fallback.
5. **Once the platform project exists, it is required.** With `CASTLE_PLATFORM_REQUIRED` (GitHub:
   `platform-required`) set in the protected pipeline configuration, the check fails without it.
   The only exception is a declared emergency: `CASTLE_PLATFORM_EMERGENCY` (GitHub:
   `platform-emergency`) holds the reason, and every report made under it says so. The switch is a
   CI variable, not a ladder level, because without the platform project the level would come
   from the merge request's own profile, which it can lower.

## Consequences

- Changing the rules is a merge request in the platform project, reviewed by the platform team.
  Every service picks the change up on its next pipeline, or on a new tag when pinned.
- GitLab: the platform project must allow the service projects in its job token allowlist, and
  the people who run pipelines need read access to it.
- GitHub: the default token reads only the repository itself, so `platform-token` needs read
  access to the platform repository. A `pull_request` workflow still runs from the pull
  request's branch; an organization ruleset that requires the workflow can close that, as GitLab setup
  step 2 does for GitLab.
- A Castle job whose `needs` is overridden must keep `castle-platform` in it.
- The risks that remain, and what to do about each, are in
  [Securing the rules](../securing-the-rules.md).
