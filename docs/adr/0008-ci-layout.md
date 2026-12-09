# 0008. Castle's own CI versus Castle in users' CI

Status: Accepted, 2026-12-09

## Decision

- **Castle's own CI** is repository housekeeping. It lives where each forge requires it:
  `.github/workflows/` today, a root `.gitlab-ci.yml` if the project is mirrored to GitLab.
- **Castle in users' CI** is a product feature. All logic stays in the CLI (`castle check`,
  `castle approvals`, `castle diagram`). Forges get thin templates shipped with the forge
  adapters under `integrations/github/` and `integrations/gitlab/`.
- How to run Castle in CI is documented in [running-in-ci.md](../running-in-ci.md).
- The temporary `ci/` folder is removed.

## Why

- Keeps rules out of YAML templates: one implementation, the same verdict on every forge.
- Matches the forge-adapter design: an adapter is a template plus a small reader of approvals.
- Workflow files need a maintainer's own push, so they stay few and simple.
