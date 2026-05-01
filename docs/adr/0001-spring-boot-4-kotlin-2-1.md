# 0001. Spring Boot 4 + Kotlin 2.1 + JVM 23

Date: 2026-03-22
Status: Accepted

## Context

Qleex is a greenfield Kotlin backend started in early 2026. We needed a
mainstream, well-supported framework + JVM combo that would still feel modern
in 18 months when we're scaling.

The choices we evaluated:

- Spring Boot 3.4 (LTS, very widely deployed) vs Spring Boot 4.0 (just GA in
  early 2026, reactive baseline + virtual threads on by default).
- Kotlin 2.0 vs 2.1 (which had K2 compiler stable + JVM target up to 23).
- JDK 21 (LTS, virtual threads) vs JDK 23 (latest non-LTS, performance work).

## Decision

Spring Boot 4.0.3 + Kotlin 2.1.10 (JVM target 23) on JDK 25.

Pin `kotlin.compilerOptions.jvmTarget = JvmTarget.JVM_23` because Kotlin 2.1.10
does not advertise JVM 25 yet — running JDK 25 with target 23 bytecode is
supported and stable. Kotlin 2.2 is the upgrade trigger that lets us remove the
pin (tracked in MEMORY.md).

## Consequences

**Easier:**
- Virtual threads and structured concurrency available out of the box.
- Jackson 3.x (`tools.jackson`) replaces 2.x — sane ISO-8601 defaults, no more
  `WRITE_DATES_AS_TIMESTAMPS` footgun.
- Kotlin 2.1 K2 compiler — measurably faster builds than 1.9.

**Harder:**
- Spring Boot 4 was very fresh at start; libraries lagged. Springdoc-openapi
  needed `springdoc-openapi-starter-webmvc-ui:3.0.1` (special build for
  Boot 4); some third-party starters required overrides for ~3 months.
- JDK 25 + Kotlin 2.1.10 emit `hs_err_pid*.log` crash dumps occasionally —
  worked around with `cleanCrashDumps` Gradle task (W1.5, commit `55c3072`).
  Root cause goes away when we move to Kotlin 2.2.

**Traded off:**
- Picking Boot 4 over 3.4 means ~6 months less battle-tested production
  signal at the time we shipped. We accepted that for the longer runway —
  Boot 3.4's LTS window narrows by mid-2027.
