# 0013. Generated resources travel in the merge request; CI checks they are current

Status: Accepted, 2026-12-10. Closes open question 5.

## Context

`castle generate` writes Strimzi resources and schema registration Jobs (ADR 0010, 0012). They
reach the cluster through Git and Argo CD. Two ways were open: CI commits the generated files
after the merge, or the author generates them and the merge request carries them.

## Decision

1. **The merge request carries the generated files.** The author runs `castle generate` for
   each target into the GitOps directory, for example `gitops/prod/strimzi` and
   `gitops/prod/registry`, and commits them with the model change.
2. **CI checks they are current.** `castle generate --check` compares the committed files with
   what Castle would generate and exits 1 when any file is missing or different, naming the
   first changed line and the command that fixes it. The GitLab template runs it as
   `castle-generated` (`CASTLE_GENERATED_DIR`, `CASTLE_GENERATE_TARGETS`); the GitHub action
   takes `generated-dir` and `generate-targets`.
3. **Argo CD syncs after the merge.** Nothing in CI writes to the GitOps directory or applies to
   a cluster.

## Consequences

- Reviewers and approvers see the exact `KafkaTopic`, `KafkaUser` and registration Job that will
  be applied, in the same diff as the model; approvals bind to what lands.
- No bot needs push rights to the default branch, and no second commit follows each merge.
- Authors need Castle locally, or copy the files from a failed check's log.
- The check covers files the model generates. A file left behind after a channel is removed is
  not detected yet; deleting it is part of the same merge request.
