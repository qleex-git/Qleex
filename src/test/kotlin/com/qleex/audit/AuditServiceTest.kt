package com.qleex.audit

import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.springframework.context.ApplicationEventPublisher
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AuditServiceTest {

    @Mock lateinit var publisher: ApplicationEventPublisher

    private lateinit var auditService: AuditService

    private val writerRepo: AuditRepository = mock()
    private lateinit var writer: AuditEventWriter

    @BeforeEach
    fun setUp() {
        auditService = AuditService(publisher)
        // The async listener is its own bean — wire a direct instance for the
        // round-trip tests so we can verify the DB-write side without spinning
        // up Spring application context.
        writer = AuditEventWriter(writerRepo)
    }

    @Test
    fun `log publishes AuditEventRecord with all fields`() {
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

        verify(publisher).publishEvent(argThat<AuditEventRecord> {
            action == "BOOKING_CREATED" &&
                this.actorId == actorId &&
                entityType == "Booking" &&
                entityId == "booking-123" &&
                metadata == """{"price":2000}""" &&
                ipAddress == "127.0.0.1" &&
                userAgent == "Mozilla/5.0"
        })
    }

    @Test
    fun `log publishes AuditEventRecord with minimal fields`() {
        auditService.log(action = "USER_LOGIN")

        verify(publisher).publishEvent(argThat<AuditEventRecord> {
            action == "USER_LOGIN" && actorId == null && entityType == null
        })
    }

    @Test
    fun `log publishes AuditEventRecord with only action and actorId`() {
        val actorId = UUID.randomUUID()

        auditService.log(action = "PROFILE_UPDATED", actorId = actorId)

        verify(publisher).publishEvent(argThat<AuditEventRecord> {
            action == "PROFILE_UPDATED" && this.actorId == actorId
        })
    }

    @Test
    fun `writer persists AuditEvent from a record`() {
        val actorId = UUID.randomUUID()
        val record = AuditEventRecord(
            action = "BOOKING_CREATED",
            actorId = actorId,
            entityType = "Booking",
            entityId = "booking-123",
            metadata = """{"price":2000}""",
            ipAddress = "127.0.0.1",
            userAgent = "Mozilla/5.0",
            reason = null,
            requestId = null,
        )

        writer.handle(record)

        verify(writerRepo).save(argThat<AuditEvent> {
            action == "BOOKING_CREATED" &&
                this.actorId == actorId &&
                entityType == "Booking" &&
                entityId == "booking-123"
        })
    }
}
