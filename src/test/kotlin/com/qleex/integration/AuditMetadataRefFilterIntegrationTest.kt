package com.qleex.integration

import com.qleex.analytics.query.AuditQueries
import com.qleex.audit.AuditEvent
import com.qleex.audit.AuditRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/**
 * Real-Postgres contract for the audit metadata-reference pivot: proves the native
 * `metadata @> jsonb_build_object(:key, :id)` containment query (and the GIN index it
 * relies on) actually selects the right rows — a mocked repository cannot.
 */
class AuditMetadataRefFilterIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var auditQueries: AuditQueries

    @Autowired lateinit var auditRepository: AuditRepository

    private fun event(action: String, metadata: String) =
        auditRepository.save(AuditEvent(action = action, entityType = "BOOKING", entityId = UUID.randomUUID().toString(), metadata = metadata))

    @Test
    fun `findByMetadataRef selects only events whose metadata contains the key-id pair`() {
        val clientA = UUID.randomUUID()
        val clientB = UUID.randomUUID()
        val serviceId = UUID.randomUUID()

        event("BOOKING_WALK_IN_CREATED", """{"clientId":"$clientA","serviceId":"$serviceId"}""")
        event("CLIENT_PAST_VISIT_ADDED", """{"clientId":"$clientA"}""")
        event("BOOKING_WALK_IN_CREATED", """{"clientId":"$clientB","serviceId":"$serviceId"}""")
        event("OTP_REQUESTED", """{"type":"PHONE"}""")

        // clientA appears in exactly 2 events.
        val byClientA = auditQueries.findByMetadataRef("clientId", clientA.toString(), null, null, null, 0, 50)
        assertEquals(2, byClientA.totalElements)
        assertEquals(2, byClientA.events.size)
        assertEquals(
            setOf("BOOKING_WALK_IN_CREATED", "CLIENT_PAST_VISIT_ADDED"),
            byClientA.events.map { it.action }.toSet(),
        )

        // serviceId appears in both walk-ins.
        assertEquals(2, auditQueries.findByMetadataRef("serviceId", serviceId.toString(), null, null, null, 0, 50).totalElements)

        // An id nobody references → empty.
        assertEquals(0, auditQueries.findByMetadataRef("clientId", UUID.randomUUID().toString(), null, null, null, 0, 50).totalElements)

        // The action filter narrows within the reference pivot.
        assertEquals(1, auditQueries.findByMetadataRef("clientId", clientA.toString(), "BOOKING_WALK_IN_CREATED", null, null, 0, 50).totalElements)
    }
}
