# Troubleshooting

## JVM crash dumps (`hs_err_pid*.log` / `replay_pid*.log`)

**Symptom.** Files named `hs_err_pid<PID>.log` and/or `replay_pid<PID>.log` appear
in the repo root (or subproject root) after a test run, `./gradlew build`, or IDE
compilation. They're already gitignored (`.gitignore:16-17`), so they never reach
the commit history — but they accumulate locally and clutter repo listings.

**Cause.** Kotlin 2.1.10 emits bytecode verified against JVM ≤23 semantics. When
the Gradle daemon launches on JDK 25 (our default runtime), the JIT verifier can
hit invariants that don't hold for the older bytecode profile and trigger a hard
JVM abort during heavy compile (Kotlin compiler + test runners running in
parallel). The abort writes the two log files.

**Mitigation in place.**
1. `build.gradle.kts` pins the Kotlin bytecode target:
   ```kotlin
   kotlin {
       compilerOptions {
           jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_23)
       }
   }
   ```
   This tells the compiler to emit bytecode the JDK 25 verifier will accept more
   reliably. It does not, however, guarantee no aborts.
2. `cleanCrashDumps` gradle task: runs automatically on every `./gradlew clean`
   and sweeps any remaining files, so they never build up.

**Recommended follow-up (not blocking).** The most robust fix is to run Gradle
on **JDK 23** until Kotlin 2.2.x ships with JDK 25 support. Two options:

* Developer-local: set `org.gradle.java.home=<JDK23>` in `~/.gradle/gradle.properties`.
* Project-wide (opt-in): add a Gradle toolchain pin in `build.gradle.kts`:
   ```kotlin
   kotlin {
       jvmToolchain(23)
   }
   ```
  Not enabled by default because forcing a specific JDK installation breaks
  developers who only have JDK 25 on PATH.

**Revisit-trigger.** When we bump to **Kotlin 2.2.x** (which supports JDK 25
target), remove the `jvmTarget = JVM_23` pin and optionally bump it to `JVM_25`.
At that point the toolchain workaround can also be dropped.

## Related

* `CLAUDE.md` — stack section lists the Kotlin/JDK pinning.
* `.gitignore` lines 16-17 — the crash dumps are excluded from commits.
