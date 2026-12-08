# 0006. Maven and JDK 21

Status: Provisional, 2026-12-08. Chosen to start phase 1 code; easy to change while the
code base is small.

## Decision

- Build: Maven, multi-module (`castle-core`, `castle-cli`). The CLI is a single shaded jar.
- JDK: 21 (current LTS used by the build image). Records, switch expressions and text blocks
  are used throughout.
- Dependencies are kept minimal for air-gapped builds: SnakeYAML Engine, Jackson, picocli,
  JUnit 5.

## Open

Gradle instead of Maven, and jlink or a GraalVM native image for distribution, are still
open (see open questions).
