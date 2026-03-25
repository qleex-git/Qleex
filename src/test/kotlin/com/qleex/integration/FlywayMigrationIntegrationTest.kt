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
            DockerImageName.parse("postgis/postgis:18-3.5").asCompatibleSubstituteFor("postgres"),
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
            "subscriptions", "salons", "favorites",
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
    fun `attestation columns are removed from trusted_devices`() {
        val columns = querySet(
            "SELECT column_name FROM information_schema.columns WHERE table_name = 'trusted_devices'",
            "column_name",
        )
        assertFalse(columns.contains("attestation_provider"), "attestation_provider column still exists")
        assertFalse(columns.contains("attestation_status"), "attestation_status column still exists")
        assertFalse(columns.contains("attested_at"), "attested_at column still exists")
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
