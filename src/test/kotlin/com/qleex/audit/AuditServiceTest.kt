package com.qleex.audit

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AuditServiceTest {

    @Mock lateinit var auditRepository: AuditRepository

    private lateinit var auditService: AuditService

    @BeforeEach
    fun setUp() {
        auditService = AuditService(auditRepository)
    }

    @Test
    fun `log saves AuditEvent with all fields`() {
        val actorId = UUID.randomUUID()

        auditService.log(
            action = "BOOKING_CREATED",
            actorId = actorId,
            entityType = "Booking",
            entityId = "booking-123",
            metadata = """{"price":2000}""",
            ipAddress = "127.0.0.1",
            userAgent = "Mozilla/5.0",
        )

        verify(auditRepository).save(argThat<AuditEvent> {
            action == "BOOKING_CREATED"
                    && this.actorId == actorId
                    && entityType == "Booking"
                    && entityId == "booking-123"
                    && metadata == """{"price":2000}"""
                    && ipAddress == "127.0.0.1"
                    && userAgent == "Mozilla/5.0"
        })
    }

    @Test
    fun `log saves AuditEvent with minimal fields`() {
        auditService.log(action = "USER_LOGIN")

        verify(auditRepository).save(argThat<AuditEvent> {
            action == "USER_LOGIN"
                    && actorId == null
                    && entityType == null
        })
    }

    @Test
    fun `log saves AuditEvent with only action and actorId`() {
        val actorId = UUID.randomUUID()

        auditService.log(action = "PROFILE_UPDATED", actorId = actorId)

        verify(auditRepository).save(argThat<AuditEvent> {
            action == "PROFILE_UPDATED" && this.actorId == actorId
        })
    }
}
