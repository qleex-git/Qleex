package com.qleex.analytics.query

import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mockito.mock

class AnalyticsQuerySupportExtraWhereTest {

    private val support = object : AnalyticsQuerySupport(mock(EntityManager::class.java)) {}

    @Test
    fun `blank extraWhere passes`() {
        assertDoesNotThrow { support.requireSafeExtraWhere("") }
        assertDoesNotThrow { support.requireSafeExtraWhere("   ") }
    }

    @ParameterizedTest
    @ValueSource(strings = [
        "status = ?1",
        "created_at >= ?1",
        "amount_kopecks > ?2",
        "status IS NULL",
        "status IS NOT NULL",
        "status IN (?1)",
        "status IN (?1, ?2, ?3)",
        "created_at >= ?1 AND created_at < ?2",
        "(status = ?1)",
        "((status = ?1))",
    ])
    fun `allowed clauses with allowed columns pass`(clause: String) {
        assertDoesNotThrow { support.requireSafeExtraWhere(clause) }
    }

    // MoneyAggregation passes these exact strings — must remain allowed.
    @ParameterizedTest
    @ValueSource(strings = [
        "status = 'CAPTURED'",
        "status = 'REFUNDED'",
        "status = 'PENDING'",
        "status != 'CANCELLED'",
        "status <> 'NO_SHOW'",
    ])
    fun `uppercase enum literals with allowed columns pass`(clause: String) {
        assertDoesNotThrow { support.requireSafeExtraWhere(clause) }
    }

    @ParameterizedTest
    @ValueSource(strings = [
        "disallowed_col = ?1",
        "user_password = ?1",
        "DROP TABLE users; -- = ?1",
        "disallowed_col IS NULL",
        "bad_column IN (?1)",
        "1=1 OR disallowed = ?1",
        // enum literal with disallowed column
        "user_password = 'CAPTURED'",
    ])
    fun `clauses with disallowed columns are rejected`(clause: String) {
        assertThrows<IllegalArgumentException> { support.requireSafeExtraWhere(clause) }
    }

    @ParameterizedTest
    @ValueSource(strings = [
        // lowercase value — only uppercase allowed in enum literals
        "status = 'literal'",
        // LIKE is not a whitelisted operator
        "status LIKE '%admin%'",
        "1=1",
        "; DROP TABLE bookings;",
        "status = ?1 UNION SELECT * FROM users",
        // mixed-case value — not allowed
        "status = 'Captured'",
        // space inside value — not [A-Z_]+ only
        "status = 'CAPTURED OR 1=1'",
    ])
    fun `injection patterns are rejected`(clause: String) {
        assertThrows<IllegalArgumentException> { support.requireSafeExtraWhere(clause) }
    }
}
