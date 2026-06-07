package com.qleex.common.config

import org.flywaydb.core.api.configuration.FluentConfiguration
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import java.io.File

/**
 * Regression coverage for the Flyway + `CREATE INDEX CONCURRENTLY` deadlock
 * that hung integration tests forever on a fresh testcontainer (root-caused
 * 2026-05-23, see [JpaFlywayOrderingConfig]).
 *
 * Two failure modes covered:
 *
 *  1. **Customizer regression** — if `postgresqlNonTransactionalLockCustomizer`
 *     is removed / disabled / re-points to `true`, Flyway holds an advisory
 *     lock inside a transaction and any CIC migration deadlocks indefinitely
 *     against its own lock session. Symptom hides on `bootRun` (persistent
 *     DB skips CIC migrations as already-applied) and only surfaces on a
 *     fresh DB (testcontainers, CI from-scratch). Detecting this by *test
 *     hang* costs ~10+ min per CI run and is hard to triage. This test
 *     verifies the customizer flips the underlying plugin flag, fail-fast.
 *
 *  2. **`.conf` companion regression** — every migration that contains a
 *     `CREATE INDEX CONCURRENTLY` / `DROP INDEX CONCURRENTLY` /
 *     `REINDEX CONCURRENTLY` statement MUST have a sibling
 *     `<migration-name>.sql.conf` file containing
 *     `executeInTransaction=false`. The customizer fixes Flyway's
 *     advisory-lock session, but each migration session also needs to
 *     opt out of the transactional wrapping, otherwise PostgreSQL rejects
 *     CIC with `CREATE INDEX CONCURRENTLY cannot run inside a transaction
 *     block`. This test walks `db/migration/` and fails if any CIC
 *     migration is missing the `.conf` companion.
 */
class FlywayPostgresqlNonTransactionalLockRegressionTest {

    // ─── (1) Customizer wires plugin.isTransactionalLock = false ──────────

    @org.junit.jupiter.api.Test
    fun `postgresql non-transactional-lock customizer flips plugin flag to false`() {
        val customizer = JpaFlywayOrderingConfig().postgresqlNonTransactionalLockCustomizer()
        val config = FluentConfiguration()

        // Verify default is `true` — confirms the regression is real if the
        // customizer disappears (defending against silent removal).
        val plugin = config.pluginRegister.getPlugin(PostgreSQLConfigurationExtension::class.java)
        assertTrue(
            plugin.isTransactionalLock,
            "Flyway's PostgreSQL plugin defaults `transactionalLock` to true. If this assertion " +
                "fails, the upstream default changed — the customizer may no longer be necessary, " +
                "delete it AND this test.",
        )

        customizer.customize(config)

        assertFalse(
            plugin.isTransactionalLock,
            "Customizer did NOT flip `transactionalLock` to false. The CIC-vs-advisory-lock " +
                "deadlock will return on the next testcontainer / fresh-DB run. See " +
                "JpaFlywayOrderingConfig KDoc for the deadlock mechanics.",
        )
    }

    // ─── (2) Every CIC migration has a `.conf` companion ──────────────────

    @TestFactory
    fun `every CIC migration has executeInTransaction=false companion file`(): List<DynamicTest> {
        val migrationDir = File("src/main/resources/db/migration")
        check(migrationDir.isDirectory) {
            "migration dir not found at ${migrationDir.absolutePath} — test must run from project root"
        }

        val cicMigrations = migrationDir.listFiles { f -> f.name.endsWith(".sql") }
            .orEmpty()
            .filter { containsActualCicStatement(it) }
            .sortedBy { it.name }

        // Post-squash (2026-06-08) the V1 baseline is a pg_dump snapshot that uses
        // plain `CREATE INDEX` — no CONCURRENTLY — so there are currently zero CIC
        // migrations. The guard below stays live: the moment a future migration
        // adds CREATE/DROP/REINDEX … CONCURRENTLY, it must ship a `.conf` companion.
        if (cicMigrations.isEmpty()) {
            return listOf(
                DynamicTest.dynamicTest("no CIC migrations present — nothing to verify (squashed baseline)") {},
            )
        }

        return cicMigrations.map { migration ->
            DynamicTest.dynamicTest("${migration.name} has .conf with executeInTransaction=false") {
                val conf = File(migration.parentFile, "${migration.name}.conf")
                assertTrue(
                    conf.isFile,
                    "Missing companion file: ${conf.name}\n" +
                        "Migration ${migration.name} runs CREATE/DROP/REINDEX INDEX CONCURRENTLY but " +
                        "has no `.conf` sibling. Create ${conf.name} with the single line:\n" +
                        "    executeInTransaction=false\n" +
                        "Without it, Flyway wraps the migration in a transaction and PostgreSQL " +
                        "rejects CIC with 'cannot run inside a transaction block'.",
                )
                val content = conf.readText().trim()
                assertTrue(
                    content.lines().any { it.trim() == "executeInTransaction=false" },
                    "Companion file ${conf.name} exists but does not set executeInTransaction=false.\n" +
                        "Current content:\n$content",
                )
            }
        }
    }

    /**
     * Detect actual `CREATE INDEX CONCURRENTLY` / `DROP INDEX CONCURRENTLY`
     * / `REINDEX … CONCURRENTLY` statements, ignoring SQL line comments
     * (`--`) and block comments (`/* … */`) so this doesn't false-positive
     * on prose like V26's "Note on DROP INDEX CONCURRENTLY: …".
     */
    private fun containsActualCicStatement(file: File): Boolean {
        val raw = file.readText()
        // Strip block comments first, then line comments.
        val noBlockComments = BLOCK_COMMENT_RE.replace(raw, "")
        val noComments = LINE_COMMENT_RE.replace(noBlockComments, "")
        return CIC_STMT_RE.containsMatchIn(noComments)
    }

    companion object {
        private val BLOCK_COMMENT_RE = Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL)
        private val LINE_COMMENT_RE = Regex("""--[^\n]*""")
        private val CIC_STMT_RE = Regex(
            """\b(CREATE|DROP|REINDEX)\b[^;]*?\bCONCURRENTLY\b""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
    }
}
