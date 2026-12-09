# 0007. Apache License 2.0

Status: Accepted, 2026-12-09

## Decision

Castle is licensed under the Apache License 2.0, with a NOTICE file.

## Why

- Explicit patent grant and patent retaliation, which legal reviews at regulated sites
  (Castle's level 4 and 5 audience) often require.
- Same license as Apache Kafka and Strimzi, so combining and contributing is frictionless.
- The license grants no trademark rights, which keeps the Castle name with the project.
- Section 5 covers inbound contributions, so no CLA is needed to start.

## Consequences

- Castle must not bundle GPL-3.0 material such as the KSTD Excalidraw library (see ADR 0004).
- Distributions keep LICENSE and NOTICE; modified files are marked as changed.
