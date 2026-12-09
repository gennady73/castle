# 0004. KSTD as inspiration only

Status: Accepted, 2026-12-08

## Context

KSTD (Kafka Streams Topology Design) is an Excalidraw notation for Kafka Streams topologies,
GPL-3.0, with no metadata on its elements and no released modelling language.

## Decision

Castle does not depend on KSTD. It keeps KSTD's label conventions
(`name | p=12, r=3 | retention=...`, `k: / v:`) in its generated diagrams and credits KSTD in
related work. Phase 1 renders Mermaid, which GitHub and GitLab show inline in merge requests.
A KSTD-like look, if wanted, comes later from Castle's own SVG renderer with its own shapes.

## Why

- Castle governs the boundary (topics, clients, owners, access), not processor internals.
- Producers and consumers come first and have no topology to draw.
- Bundling GPL-3.0 shapes would constrain Castle's own license.
