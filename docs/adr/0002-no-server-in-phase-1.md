# 0002. No server in phase 1, Git as the database

Status: Accepted, 2026-12-08

## Decision

Phase 1 ships a library, a CLI and a CI job. Models, profiles, verdicts and approvals live in
Git and the merge request. The catalog is a snapshot file refreshed by a scheduled job.

## Why

- Proves the core idea (ladder, profile, check) without building auth, sessions or an API.
- Git is the single source of truth; nothing can drift from it.
- Traceability and separation of duties come from the forge, which auditors already trust.
- Air-gapped by default: a jar and an image are easy to mirror, nothing to operate.
- Small security surface: nothing listens on a port.
- Low adoption cost: one CI job.
- A later server wraps the same core, so nothing is thrown away.

## Costs

- No shared web UI in phase 1. Architects see the verdict and a Mermaid diagram in the MR.
- Completion values come from a snapshot that can be a few hours old. CI stays the final word.
