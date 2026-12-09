# 0005. Evidence storage by level

Status: Accepted, 2026-12-08 (store product not chosen)

## Decision

- Levels 0 to 3: evidence is the CI artifact plus a pointer in the merge request.
- Levels 4 and 5: an object store with the S3 API and Object Lock, through an adapter.
  - Layout: `evidence/<tenant>/<model-hash>/<run-id>/` with a manifest of sha256 hashes.
    The manifest is signed at level 5.
  - Retention per level comes from the profile, applied with lifecycle rules and Object Lock
    retain-until dates. Test in governance mode before using compliance mode.
- Castle requires "S3 API with Object Lock" and does not ship storage. MinIO Community Edition
  is not a basis (no community binaries since October 2025, repository archived in 2026).

## Consequences

Phase 1 needs no storage. The verdict already carries the model hash that keys the layout.
