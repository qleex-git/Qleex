package com.qleex.integration

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FlywayMigrationIntegrationTest : AbstractIntegrationTest() {

    @Test
    fun `all core tables are created by migrations`() {
        val expectedTables = setOf(
            "users",
            "user_auth_identities",
            "refresh_tokens",
            "audit_events",
            "master_profiles",
            "master_services",
            "master_schedules",
            "master_portfolio_photos",
            "bookings",
            "otp_codes",
            "telegram_login_sessions",
            "outbox_events",
            "payments",
            "master_payout_settings",
            "subscriptions",
            "salons",
            "analytics_events",
            "reviews",
            "telegram_link_tokens",
        )

        val actualTables = mutableSetOf<String>()

        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT tablename FROM pg_tables WHERE schemaname = 'public'"
            ).use { stmt ->
                val rs = stmt.executeQuery()
                while (rs.next()) {
                    actualTables.add(rs.getString("tablename"))
                }
            }
        }

        for (table in expectedTables) {
            assertTrue(
                actualTables.contains(table),
                "Expected table '$table' to exist but it was not found. Actual tables: $actualTables"
            )
        }
    }

    @Test
    fun `performance indexes from V13 exist`() {
        val expectedIndexes = setOf(
            "idx_bookings_master_starts_status",
            "idx_master_schedules_master_day",
            "idx_bookings_status_ends",
            "idx_master_services_master_active",
        )

        val actualIndexes = mutableSetOf<String>()

        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'"
            ).use { stmt ->
                val rs = stmt.executeQuery()
                while (rs.next()) {
                    actualIndexes.add(rs.getString("indexname"))
                }
            }
        }

        for (index in expectedIndexes) {
            assertTrue(
                actualIndexes.contains(index),
                "Expected index '$index' to exist but it was not found. Actual indexes: $actualIndexes"
            )
        }
    }

    @Test
    fun `btree_gist extension and GIST exclusion constraint exist`() {
        // Verify btree_gist extension is installed
        var btreeGistExists = false
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "SELECT 1 FROM pg_extension WHERE extname = 'btree_gist'"
            ).use { stmt ->
                val rs = stmt.executeQuery()
                btreeGistExists = rs.next()
            }
        }
        assertTrue(btreeGistExists, "btree_gist extension should be installed")

        // Verify GIST exclusion constraint exists on bookings table
        var gistConstraintExists = false
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                """
                SELECT 1 FROM pg_constraint
                WHERE conname = 'no_master_double_booking'
                  AND contype = 'x'
                """.trimIndent()
            ).use { stmt ->
                val rs = stmt.executeQuery()
                gistConstraintExists = rs.next()
            }
        }
        assertTrue(gistConstraintExists, "GIST exclusion constraint 'no_master_double_booking' should exist on bookings table")
    }
}
