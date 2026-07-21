package com.qleex.integration

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.sql.Connection
import java.sql.DriverManager

@Tag("integration")
class FlywayMigrationIntegrationTest {

    companion object {
        private val postgres: PostgreSQLContainer<*> = PostgreSQLContainer(
            DockerImageName.parse("postgis/postgis:18-3.6").asCompatibleSubstituteFor("postgres"),
        )
            .withDatabaseName("qleex_test")
            .withUsername("qleex")
            .withPassword("qleex")

        private lateinit var connection: Connection

        @BeforeAll
        @JvmStatic
        fun setup() {
            postgres.start()
            Flyway.configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
                .locations("classpath:db/migration")
                .load()
                .migrate()
            connection = DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password)
        }
    }

    @Test
    fun `all tables are created by V1 init migration`() {
        val expectedTables = setOf(
            // Core
            "users", "user_auth_identities", "refresh_tokens", "audit_events",
            // Masters
            "master_profiles", "master_services", "master_schedules", "master_portfolio_photos",
            "master_schedule_exceptions", "master_slug_history", "master_time_blocks",
            "master_tags", "master_payout_settings",
            // Bookings
            "bookings", "booking_services", "booking_intents", "booking_chat_threads",
            "recurring_bookings",
            // Payments
            "payments", "refunds", "payouts", "webhook_events",
            "saved_payment_methods", "card_binding_intents", "payment_reconfirmation_intents",
            "trusted_devices",
            // Reviews
            "reviews", "review_photos",
            // Notifications
            "inbox_notifications", "notification_deliveries", "user_notification_preferences",
            "notification_category_opt_outs", "push_endpoints", "push_delivery_attempts",
            // Analytics
            "analytics_events", "daily_stats", "hourly_booking_stats", "alert_incidents",
            // Auth
            "otp_codes", "telegram_login_sessions", "telegram_link_tokens",
            // Platform
            "salons", "favorites",
            "promo_codes", "promo_usages",
            "gift_cards", "gift_card_usages",
            "service_packages", "client_packages", "service_variants",
            // CRM
            "client_notes", "client_tag_assignments", "visit_photos",
            // Chat
            "chat_messages", "chat_read_cursors",
            // Retention
            "retention_reminders", "waitlist_entries",
            // Content
            "intake_forms", "intake_responses",
            // Outbox
            "outbox_events",
            // Consent
            "consent_preferences", "consent_audit_log",
        )

        val actualTables = querySet(
            "SELECT tablename FROM pg_tables WHERE schemaname = 'public'",
            "tablename",
        )

        for (table in expectedTables) {
            assertTrue(
                actualTables.contains(table),
                "Expected table '$table' not found. Actual: $actualTables",
            )
        }
    }

    @Test
    fun `critical indexes exist`() {
        val expectedIndexes = setOf(
            // Performance (ex-V13)
            "idx_bookings_master_starts_status",
            "idx_master_schedules_master_day",
            "idx_bookings_status_ends",
            "idx_master_services_master_active",
            // Trigram search (ex-V17)
            "idx_master_profiles_display_name_trgm",
            "idx_master_services_name_trgm",
            // Geo (ex-V63)
            "idx_master_profiles_location",
            // Consent (ex-V82)
            "uq_consent_device_anon",
            "uq_consent_user",
        )

        val actualIndexes = querySet(
            "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'",
            "indexname",
        )

        for (index in expectedIndexes) {
            assertTrue(
                actualIndexes.contains(index),
                "Expected index '$index' not found. Actual indexes: $actualIndexes",
            )
        }
    }

    @Test
    fun `extensions are installed`() {
        val extensions = querySet(
            "SELECT extname FROM pg_extension WHERE extname IN ('btree_gist','pg_trgm','postgis')",
            "extname",
        )
        assertTrue(extensions.contains("btree_gist"), "btree_gist extension missing")
        assertTrue(extensions.contains("pg_trgm"), "pg_trgm extension missing")
        assertTrue(extensions.contains("postgis"), "postgis extension missing")
    }

    @Test
    fun `booking_number_seq sequence exists`() {
        val sequences = querySet(
            "SELECT sequencename FROM pg_sequences WHERE schemaname = 'public'",
            "sequencename",
        )
        assertTrue(sequences.contains("booking_number_seq"), "booking_number_seq missing")
    }

    @Test
    fun `update_master_location function and trigger exist`() {
        val functions = querySet(
            "SELECT proname FROM pg_proc WHERE pronamespace = 'public'::regnamespace AND proname = 'update_master_location'",
            "proname",
        )
        assertTrue(functions.contains("update_master_location"), "update_master_location function missing")

        val triggers = querySet(
            "SELECT tgname FROM pg_trigger WHERE tgname = 'trg_master_location'",
            "tgname",
        )
        assertTrue(triggers.contains("trg_master_location"), "trg_master_location trigger missing")
    }

    @Test
    fun `GIST exclusion constraints exist on bookings and time_blocks`() {
        val exclusionConstraints = querySet(
            "SELECT conname FROM pg_constraint WHERE contype = 'x'",
            "conname",
        )
        assertTrue(
            exclusionConstraints.contains("no_master_double_booking"),
            "GIST exclusion constraint 'no_master_double_booking' missing on bookings",
        )
        assertTrue(
            exclusionConstraints.contains("master_time_blocks_master_id_tstzrange_excl"),
            "GIST exclusion constraint missing on master_time_blocks",
        )
    }

    @Test
    fun `provider CHECK constraints are correct (no YOOKASSA, no STRIPE, no duplicate chk)`() {
        val constraints = mutableMapOf<String, String>()
        connection.prepareStatement(
            """
            SELECT conname, pg_get_constraintdef(oid) as def
            FROM pg_constraint
            WHERE conname LIKE '%provider%' OR conname LIKE '%source_check%'
            """.trimIndent(),
        ).use { stmt ->
            val rs = stmt.executeQuery()
            while (rs.next()) {
                constraints[rs.getString("conname")] = rs.getString("def")
            }
        }

        for ((name, def) in constraints) {
            assertFalse(
                def.contains("YOOKASSA", ignoreCase = true),
                "Constraint '$name' still contains YOOKASSA: $def",
            )
            assertFalse(
                def.contains("STRIPE", ignoreCase = true),
                "Constraint '$name' still contains STRIPE: $def",
            )
        }

        // Required constraints exist
        assertTrue(constraints.containsKey("payments_provider_check"), "payments_provider_check missing")
        assertTrue(constraints.containsKey("webhook_events_source_check"), "webhook_events_source_check missing")
        assertTrue(constraints.containsKey("payouts_provider_check"), "payouts_provider_check missing")

        // Duplicate V42 constraints must be gone
        assertFalse(constraints.containsKey("chk_cbi_provider"), "Legacy chk_cbi_provider still exists")
        assertFalse(constraints.containsKey("chk_payments_provider"), "Legacy chk_payments_provider still exists")
        assertFalse(constraints.containsKey("chk_spm_provider"), "Legacy chk_spm_provider still exists")
    }

    @Test
    fun `V69 widens push_endpoints provider CHECK to native transports RUSTORE and HMS`() {
        val def = connection.prepareStatement(
            "SELECT pg_get_constraintdef(oid) AS def FROM pg_constraint WHERE conname = 'push_endpoints_provider_check'",
        ).use { stmt ->
            stmt.executeQuery().use { rs ->
                assertTrue(rs.next(), "push_endpoints_provider_check constraint missing")
                requireNotNull(rs.getString("def")) { "constraint def is null" }
            }
        }
        assertTrue(def.contains("RUSTORE"), "provider CHECK must allow RUSTORE (RuStore push): $def")
        assertTrue(def.contains("HMS"), "provider CHECK must allow HMS (Huawei push): $def")
        assertTrue(
            def.contains("WEB_PUSH") && def.contains("APNS") && def.contains("FCM"),
            "existing transports (WEB_PUSH/APNS/FCM) must be preserved: $def",
        )
    }

    @Test
    fun `attestation columns are removed from trusted_devices`() {
        val columns = querySet(
            "SELECT column_name FROM information_schema.columns WHERE table_name = 'trusted_devices'",
            "column_name",
        )
        assertFalse(columns.contains("attestation_provider"), "attestation_provider column still exists")
        assertFalse(columns.contains("attestation_status"), "attestation_status column still exists")
        assertFalse(columns.contains("attested_at"), "attested_at column still exists")
    }

    // ── V25 audit_hash_chain ───────────────────────────────────────────

    @Test
    fun `V25 audit_events has prev_hash and current_hash columns NOT NULL`() {
        val cols = mutableMapOf<String, String>()
        connection.prepareStatement(
            """
            SELECT column_name, is_nullable
              FROM information_schema.columns
             WHERE table_name = 'audit_events' AND column_name IN ('prev_hash', 'current_hash')
            """.trimIndent()
        ).use { stmt ->
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    cols[rs.getString("column_name")] = rs.getString("is_nullable")
                }
            }
        }
        assertTrue(cols.containsKey("prev_hash"), "prev_hash column missing")
        assertTrue(cols.containsKey("current_hash"), "current_hash column missing")
        assertTrue(cols["prev_hash"] == "NO", "prev_hash should be NOT NULL, got: ${cols["prev_hash"]}")
        assertTrue(cols["current_hash"] == "NO", "current_hash should be NOT NULL, got: ${cols["current_hash"]}")
    }

    @Test
    fun `V25 trigger fills hash on INSERT and forms a chain`() {
        // Insert two events; trigger must populate hashes and link them.
        connection.createStatement().use { it.execute("DELETE FROM audit_events WHERE action LIKE 'IT_%'") }
        connection.prepareStatement(
            """
            INSERT INTO audit_events (id, action, metadata, created_at)
            VALUES (gen_random_uuid(), 'IT_FIRST',  '{"n":1}'::jsonb, NOW()),
                   (gen_random_uuid(), 'IT_SECOND', '{"n":2}'::jsonb, NOW() + interval '1 millisecond')
            """.trimIndent()
        ).use { it.execute() }

        val rows = mutableListOf<Triple<String, String, String>>() // action, prev, curr
        connection.prepareStatement(
            "SELECT action, prev_hash, current_hash FROM audit_events WHERE action LIKE 'IT_%' ORDER BY created_at ASC"
        ).use { stmt ->
            stmt.executeQuery().use { rs ->
                while (rs.next()) {
                    rows.add(Triple(rs.getString("action"), rs.getString("prev_hash"), rs.getString("current_hash")))
                }
            }
        }
        assertTrue(rows.size == 2, "expected 2 IT_ rows, got ${rows.size}")
        // Both hashes are 64-hex
        rows.forEach { (act, prev, curr) ->
            assertTrue(prev.length == 64 && curr.length == 64, "$act: hash length wrong (prev=${prev.length}, curr=${curr.length})")
            assertTrue(prev.matches(Regex("[0-9a-f]+")), "$act: prev_hash not hex: $prev")
            assertTrue(curr.matches(Regex("[0-9a-f]+")), "$act: current_hash not hex: $curr")
        }
        // chain link: second.prev_hash == first.current_hash
        assertTrue(rows[1].second == rows[0].third, "chain link broken: second.prev=${rows[1].second}, first.curr=${rows[0].third}")
    }

    @Test
    fun `V25 RLS denies UPDATE and DELETE for non-superuser role (app role contract)`() {
        // Testcontainers default user (`qleex`) — superuser, bypass'ит RLS. Это именно тот
        // случай который мы предупреждаем в COMMENT ON TABLE. В проде app-role должна быть
        // non-superuser. Тест эмулирует prod-конфигурацию через ad-hoc role.
        connection.createStatement().use { stmt ->
            stmt.execute("DROP ROLE IF EXISTS qleex_app_test")
            stmt.execute("CREATE ROLE qleex_app_test LOGIN PASSWORD 'test'")
            stmt.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON audit_events TO qleex_app_test")
        }

        // Insert event as superuser (RLS allows INSERT anyway).
        connection.createStatement().use { it.execute("DELETE FROM audit_events WHERE action = 'IT_RLS'") }
        connection.prepareStatement(
            "INSERT INTO audit_events (id, action, created_at) VALUES (gen_random_uuid(), 'IT_RLS', NOW())"
        ).use { it.execute() }

        // Reconnect как non-superuser → теперь RLS реально применяется.
        DriverManager.getConnection(postgres.jdbcUrl, "qleex_app_test", "test").use { appConn ->
            val updated = appConn.createStatement().use {
                it.executeUpdate("UPDATE audit_events SET action = 'TAMPERED' WHERE action = 'IT_RLS'")
            }
            assertTrue(updated == 0, "RLS should deny UPDATE for non-superuser; got $updated rows updated")

            val deleted = appConn.createStatement().use {
                it.executeUpdate("DELETE FROM audit_events WHERE action = 'IT_RLS'")
            }
            assertTrue(deleted == 0, "RLS should deny DELETE for non-superuser; got $deleted rows deleted")
        }
    }

    @Test
    fun `V25 superuser bypasses RLS — documented attack surface (rolsuper must be false in prod)`() {
        // Этот тест документирует hazard: PostgreSQL superuser ВСЕГДА bypass'ит RLS, даже
        // с FORCE ROW LEVEL SECURITY. Ops-checklist требует чтобы prod-role была non-superuser.
        // См. docs/secrets-rotation.md ops checklist.
        connection.createStatement().use { it.execute("DELETE FROM audit_events WHERE action = 'IT_RLS_SUPER'") }
        connection.prepareStatement(
            "INSERT INTO audit_events (id, action, created_at) VALUES (gen_random_uuid(), 'IT_RLS_SUPER', NOW())"
        ).use { it.execute() }

        // Testcontainers user — superuser → UPDATE проходит, что подтверждает hazard.
        val updated = connection.createStatement().use {
            it.executeUpdate("UPDATE audit_events SET action = 'TAMPERED' WHERE action = 'IT_RLS_SUPER'")
        }
        assertTrue(updated == 1, "Superuser should bypass RLS — verifies the documented hazard")
    }

    @Test
    fun `V2 canonical_audit_payload is STABLE (timezone() is stable — marker corrected)`() {
        // V2 changed the marker IMMUTABLE → STABLE: the body calls timezone('UTC',…)
        // which PG classifies STABLE, so IMMUTABLE was over-restrictive. Body is
        // byte-identical, so the hash-chain test above (which inserts + verifies the
        // chain links) confirms the audit output is unchanged.
        val volatility = mutableListOf<String>()
        connection.prepareStatement(
            """
            SELECT provolatile FROM pg_proc WHERE proname = 'canonical_audit_payload'
            """.trimIndent()
        ).use { stmt ->
            stmt.executeQuery().use { rs ->
                while (rs.next()) volatility.add(rs.getString("provolatile"))
            }
        }
        assertTrue(volatility.isNotEmpty(), "canonical_audit_payload function not found")
        assertTrue(volatility[0] == "s", "expected STABLE (s) after V2, got: ${volatility[0]}")
    }

    @Test
    fun `V2 drops redundant pending index and adds full FK-coverage indexes`() {
        val idx = querySet(
            "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'",
            "indexname",
        )
        // H1: redundant superset dropped; the narrower retryable index must remain.
        assertFalse(idx.contains("idx_notif_delivery_pending"), "idx_notif_delivery_pending should be dropped by V2")
        assertTrue(idx.contains("idx_notification_deliveries_retryable"), "idx_notification_deliveries_retryable must remain")
        // H2/H3/H4: full FK-coverage indexes added.
        assertTrue(idx.contains("idx_spm_user_id"), "saved_payment_methods(user_id) index missing")
        assertTrue(idx.contains("idx_push_endpoints_user_id"), "push_endpoints(user_id) index missing")
        assertTrue(idx.contains("idx_waitlist_entries_client_id"), "waitlist_entries(client_id) index missing")
    }

    // ── V66 review follow-ups (2026-06-24) ───────────────────────────────

    @Test
    fun `V66 inbox_notifications type CHECK allows LOW_STOCK (inventory alert no longer rolls back)`() {
        val def = constraintDef("inbox_notifications_type_check")
        assertTrue(def != null, "inbox_notifications_type_check constraint missing")
        assertTrue(
            def!!.contains("LOW_STOCK"),
            "LOW_STOCK must be permitted in inbox_notifications.type CHECK; got: $def",
        )
    }

    @Test
    fun `V66 inserting a LOW_STOCK inbox row succeeds`() {
        // Direct proof of the critical fix: the value LowStockNotifier writes must satisfy the type CHECK.
        // user_id has a FK to users(id), so seed a throwaway user; the whole probe is rolled back so it
        // leaves no residue on the shared container.
        connection.autoCommit = false
        try {
            connection.createStatement().use { stmt ->
                stmt.execute(
                    "INSERT INTO users (id, role) VALUES ('0badf00d-0000-4000-8000-00000000beef', 'CLIENT')",
                )
                val inserted = stmt.executeUpdate(
                    """
                    INSERT INTO inbox_notifications (user_id, type, title, body)
                    VALUES ('0badf00d-0000-4000-8000-00000000beef', 'LOW_STOCK', 'IT_LOW_STOCK', 'x')
                    """.trimIndent(),
                )
                assertTrue(inserted == 1, "LOW_STOCK inbox insert should succeed after V66; got $inserted")
            }
        } finally {
            connection.rollback()
            connection.autoCommit = true
        }
    }

    @Test
    fun `V66 adds retail_sales client FK, stub-per-master unique, material_consumptions partial unique`() {
        val fks = querySet(
            "SELECT conname FROM pg_constraint WHERE contype = 'f' AND conname = 'retail_sales_client_fk'",
            "conname",
        )
        assertTrue(fks.contains("retail_sales_client_fk"), "retail_sales_client_fk FK missing")

        val idx = querySet(
            "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'",
            "indexname",
        )
        assertTrue(idx.contains("idx_retail_sales_client"), "idx_retail_sales_client missing")
        assertTrue(idx.contains("uq_users_stub_phone_per_master"), "uq_users_stub_phone_per_master missing")
        assertTrue(
            idx.contains("uq_material_consumptions_booking_service"),
            "uq_material_consumptions_booking_service (partial unique) missing",
        )
    }

    // ── V83 master_profiles.slot_step_minutes («шаг записи») ─────────────

    @Test
    fun `V83 adds slot_step_minutes NOT NULL default 15 with a CHECK on the allowed steps`() {
        val meta = mutableMapOf<String, String?>()
        connection.prepareStatement(
            """
            SELECT is_nullable, column_default, data_type
              FROM information_schema.columns
             WHERE table_name = 'master_profiles' AND column_name = 'slot_step_minutes'
            """.trimIndent(),
        ).use { stmt ->
            stmt.executeQuery().use { rs ->
                assertTrue(rs.next(), "master_profiles.slot_step_minutes column missing")
                meta["is_nullable"] = rs.getString("is_nullable")
                meta["column_default"] = rs.getString("column_default")
                meta["data_type"] = rs.getString("data_type")
            }
        }
        assertTrue(meta["is_nullable"] == "NO", "slot_step_minutes must be NOT NULL, got ${meta["is_nullable"]}")
        assertTrue(meta["data_type"] == "integer", "slot_step_minutes must be integer, got ${meta["data_type"]}")
        assertTrue(
            meta["column_default"]?.startsWith("15") == true,
            "default must be 15 (the legacy engine grid), got ${meta["column_default"]}",
        )

        val def = constraintDef("master_profiles_slot_step_minutes_check")
        assertTrue(def != null, "master_profiles_slot_step_minutes_check constraint missing")
        for (allowed in listOf("5", "10", "15", "20", "30", "60")) {
            assertTrue(def!!.contains(allowed), "CHECK must permit $allowed: $def")
        }

        // Added NOT VALID then VALIDATEd (lock-cheap shape) — the end state must still be
        // a validated constraint, otherwise pre-existing rows would go unchecked.
        val validated = connection.prepareStatement(
            "SELECT convalidated FROM pg_constraint WHERE conname = 'master_profiles_slot_step_minutes_check'",
        ).use { stmt ->
            stmt.executeQuery().use { rs ->
                assertTrue(rs.next(), "constraint row missing")
                rs.getBoolean("convalidated")
            }
        }
        assertTrue(validated, "the CHECK must end up VALIDATED, not left NOT VALID")
    }

    @Test
    fun `V83 CHECK rejects an off-grid slot step at the database level`() {
        connection.autoCommit = false
        try {
            connection.createStatement().use { stmt ->
                stmt.execute(
                    "INSERT INTO users (id, role) VALUES ('0badf00d-0000-4000-8000-0000000005ec', 'MASTER')",
                )
                // Allowed value → accepted.
                val ok = stmt.executeUpdate(
                    """
                    INSERT INTO master_profiles (user_id, display_name, city, slot_step_minutes)
                    VALUES ('0badf00d-0000-4000-8000-0000000005ec', 'IT_STEP', 'Москва', 30)
                    """.trimIndent(),
                )
                assertTrue(ok == 1, "step 30 must be accepted; got $ok")

                // Off-grid value → CHECK violation.
                var rejected = false
                try {
                    stmt.executeUpdate(
                        "UPDATE master_profiles SET slot_step_minutes = 7 WHERE display_name = 'IT_STEP'",
                    )
                } catch (e: java.sql.SQLException) {
                    rejected = true
                    assertTrue(
                        e.message?.contains("slot_step_minutes") == true,
                        "expected the slot_step_minutes CHECK to fire, got: ${e.message}",
                    )
                }
                assertTrue(rejected, "step 7 must be rejected by master_profiles_slot_step_minutes_check")
            }
        } finally {
            connection.rollback()
            connection.autoCommit = true
        }
    }

    // ── V84 salon_masters.slot_step_minutes / V85 slot_type ──────────────

    @Test
    fun `V84 adds slot_step_minutes to salon_masters with the same shape as master_profiles`() {
        val meta = columnMeta("salon_masters", "slot_step_minutes")
        assertTrue(meta != null, "salon_masters.slot_step_minutes column missing")
        assertTrue(meta!!.nullable == "NO", "slot_step_minutes must be NOT NULL, got ${meta.nullable}")
        assertTrue(meta.dataType == "integer", "slot_step_minutes must be integer, got ${meta.dataType}")
        assertTrue(
            meta.default?.startsWith("15") == true,
            "default must be 15 (the grid the salon path already used), got ${meta.default}",
        )

        val def = constraintDef("salon_masters_slot_step_minutes_check")
        assertTrue(def != null, "salon_masters_slot_step_minutes_check constraint missing")
        for (allowed in listOf("5", "10", "15", "20", "30", "60")) {
            assertTrue(def!!.contains(allowed), "CHECK must permit $allowed: $def")
        }
        assertTrue(
            isValidated("salon_masters_slot_step_minutes_check"),
            "the CHECK must end up VALIDATED, not left NOT VALID",
        )
    }

    @Test
    fun `V85 adds slot_type to both master_profiles and salon_masters, defaulting to FIXED`() {
        for (table in listOf("master_profiles", "salon_masters")) {
            val meta = columnMeta(table, "slot_type")
            assertTrue(meta != null, "$table.slot_type column missing")
            assertTrue(meta!!.nullable == "NO", "$table.slot_type must be NOT NULL, got ${meta.nullable}")
            // Enum-as-TEXT, per the repo convention (@Enumerated(EnumType.STRING)).
            assertTrue(meta.dataType == "text", "$table.slot_type must be text, got ${meta.dataType}")
            assertTrue(
                meta.default?.contains("FIXED") == true,
                "$table.slot_type must default to FIXED (the legacy behaviour), got ${meta.default}",
            )

            val def = constraintDef("${table}_slot_type_check")
            assertTrue(def != null, "${table}_slot_type_check constraint missing")
            assertTrue(def!!.contains("FIXED"), "CHECK must permit FIXED: $def")
            assertTrue(def.contains("PACKED"), "CHECK must permit PACKED: $def")
            assertTrue(isValidated("${table}_slot_type_check"), "$table slot_type CHECK must end up VALIDATED")
        }
    }

    @Test
    fun `V85 CHECK rejects an unknown slot type at the database level`() {
        connection.autoCommit = false
        try {
            connection.createStatement().use { stmt ->
                stmt.execute(
                    "INSERT INTO users (id, role) VALUES ('0badf00d-0000-4000-8000-0000000005ed', 'MASTER')",
                )
                val ok = stmt.executeUpdate(
                    """
                    INSERT INTO master_profiles (user_id, display_name, city, slot_type)
                    VALUES ('0badf00d-0000-4000-8000-0000000005ed', 'IT_TYPE', 'Москва', 'PACKED')
                    """.trimIndent(),
                )
                assertTrue(ok == 1, "PACKED must be accepted; got $ok")

                var rejected = false
                try {
                    stmt.executeUpdate(
                        "UPDATE master_profiles SET slot_type = 'SPREAD' WHERE display_name = 'IT_TYPE'",
                    )
                } catch (e: java.sql.SQLException) {
                    rejected = true
                    assertTrue(
                        e.message?.contains("slot_type") == true,
                        "expected the slot_type CHECK to fire, got: ${e.message}",
                    )
                }
                assertTrue(rejected, "an unknown slot type must be rejected by the CHECK")
            }
        } finally {
            connection.rollback()
            connection.autoCommit = true
        }
    }

    private data class ColumnMeta(val nullable: String?, val default: String?, val dataType: String?)

    private fun columnMeta(table: String, column: String): ColumnMeta? {
        connection.prepareStatement(
            """
            SELECT is_nullable, column_default, data_type
              FROM information_schema.columns
             WHERE table_name = ? AND column_name = ?
            """.trimIndent(),
        ).use { stmt ->
            stmt.setString(1, table)
            stmt.setString(2, column)
            stmt.executeQuery().use { rs ->
                if (!rs.next()) return null
                return ColumnMeta(
                    rs.getString("is_nullable"),
                    rs.getString("column_default"),
                    rs.getString("data_type"),
                )
            }
        }
    }

    /** Added `NOT VALID` then `VALIDATE`d (lock-cheap shape) — the END state must be validated,
     *  otherwise pre-existing rows would go unchecked forever. */
    private fun isValidated(name: String): Boolean {
        connection.prepareStatement(
            "SELECT convalidated FROM pg_constraint WHERE conname = ?",
        ).use { stmt ->
            stmt.setString(1, name)
            stmt.executeQuery().use { rs ->
                assertTrue(rs.next(), "constraint $name missing")
                return rs.getBoolean("convalidated")
            }
        }
    }

    private fun constraintDef(name: String): String? {
        connection.prepareStatement(
            "SELECT pg_get_constraintdef(oid) AS def FROM pg_constraint WHERE conname = ?",
        ).use { stmt ->
            stmt.setString(1, name)
            stmt.executeQuery().use { rs ->
                return if (rs.next()) rs.getString("def") else null
            }
        }
    }

    private fun querySet(sql: String, column: String): Set<String> {
        val result = mutableSetOf<String>()
        connection.prepareStatement(sql).use { stmt ->
            val rs = stmt.executeQuery()
            while (rs.next()) {
                result.add(rs.getString(column))
            }
        }
        return result
    }
}
