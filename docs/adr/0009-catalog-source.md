# 0009. Catalog source: generated from Git; live discovery only proposes

Status: Accepted, 2026-12-09

## Context

The request check needs a catalog snapshot: teams with prefixes and members, existing topics
with owners, and schema subjects. Options were a hand-maintained file, a snapshot generated from
existing sources, or live lookups at check time.

## Decision

1. **The catalog is generated from the sources of truth and committed to Git.**
   `castle catalog build` reads:

   | Part | Source |
   |---|---|
   | Topics, owners, classification | Strimzi `KafkaTopic` resources in the GitOps repository, owner and classification as labels |
   | Teams and prefixes | `teams.yaml` in the platform repository |
   | Team members | GitLab group members or GitHub team members, so approvers' logins match; static members in `teams.yaml` as a fallback |
   | Schema subjects | The schema registry's `/subjects` endpoint (Confluent-compatible; Apicurio serves it too) |

   A scheduled pipeline runs it per environment and commits `catalog.json` when the content
   changes. Git stays the single source of truth for what runs in production.

2. **The check stays pure.** It reads the committed snapshot, never a live system. The verdict
   records the catalog hash, so every verdict can be reproduced.

3. **Live discovery is allowed in lower environments, and only proposes.** A later
   `castle discover` reads a dev or staging cluster (Kafka Admin API, schema registry) and writes
   a *draft model* as a baseline for promoting a service to production. It never feeds the
   catalog, and the draft goes through the normal request check at the target level. Facts the
   cluster cannot know (owner, purpose, classification) are left empty, so the check fails until
   a person fills them in.

4. **A hand-edited catalog exists only as break-glass.** An emergency override file
   (`catalog-break-glass.yaml`) is applied last, for experts only, for example during a forge
   outage. Every entry needs an id, a reason, who approved it and an expiry at most 7 days
   ahead (configurable). Expired entries are ignored. Active entries are recorded in the catalog,
   and every verdict that uses that catalog carries a notice. The file is protected with
   CODEOWNERS.

5. **Sources sit behind a `CatalogSource` interface,** so Backstage, LDAP or other forges can be
   added without touching the check.

## Consequences

- Topics created outside Git do not appear in the catalog. Comparing the catalog with the live
  cluster is the level 5 `no-drift` control, later.
- Members come from the forge, which also settles how team identity is resolved (open question 5).
- The snapshot can be a few hours old. CI remains the final word.
