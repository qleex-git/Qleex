package com.qleex.audit

import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.fixtures.TestIdHelper
import com.qleex.storage.StorageService
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuditHashSealSchedulerTest {

    @Mock lateinit var auditRepository: AuditRepository
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var storageService: StorageService
    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()
    private val fixedNow: Instant = Instant.parse("2026-04-28T03:30:00Z")
    private val clock: Clock = Clock.fixed(fixedNow, ZoneOffset.UTC)

    private fun newScheduler(enabled: Boolean = true): AuditHashSealScheduler {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        return AuditHashSealScheduler(
            auditRepository, auditService, storageService, executor, meterRegistry, clock,
            sealEnabled = enabled,
            keyPrefix = "audit-heads",
        )
    }

    private fun headEvent(): AuditEvent {
        val event = AuditEvent(
            action = "PAYMENT_CAPTURED",
            createdAt = Instant.parse("2026-04-28T02:00:00Z"),
        )
        TestIdHelper.setId(event, UUID.fromString("11111111-1111-1111-1111-111111111111"))
        // current_hash + prev_hash через reflection — they're insertable=false и обычно set'ятся PG.
        AuditEvent::class.java.getDeclaredField("currentHash").apply {
            isAccessible = true; set(event, "abc123def456")
        }
        AuditEvent::class.java.getDeclaredField("prevHash").apply {
            isAccessible = true; set(event, "0000000000000000")
        }
        return event
    }

    @Test
    fun `seal disabled by flag does nothing`() {
        val scheduler = newScheduler(enabled = false)

        scheduler.seal()

        verifyNoInteractions(auditRepository, storageService, auditService)
    }

    @Test
    fun `seal with empty audit_events skips upload`() {
        val scheduler = newScheduler()
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc()).thenReturn(null)

        scheduler.seal()

        verify(storageService, never()).uploadObject(any(), any(), any())
        assertEquals(1.0, meterRegistry.counter("audit.seal.skipped", "reason", "empty").count(), 0.01)
    }

    @Test
    fun `seal uploads JSON with head data to expected key`() {
        val scheduler = newScheduler()
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc()).thenReturn(headEvent())
        whenever(auditRepository.countSince(any())).thenReturn(42L)

        scheduler.seal()

        val keyCaptor = argumentCaptor<String>()
        val bytesCaptor = argumentCaptor<ByteArray>()
        val ctCaptor = argumentCaptor<String>()
        verify(storageService).uploadObject(keyCaptor.capture(), bytesCaptor.capture(), ctCaptor.capture())

        assertEquals("audit-heads/2026-04-28.json", keyCaptor.firstValue)
        assertEquals("application/json", ctCaptor.firstValue)
        val payload = String(bytesCaptor.firstValue)
        assertTrue(payload.contains("\"date\":\"2026-04-28\""), "payload=$payload")
        assertTrue(payload.contains("\"head_hash\":\"abc123def456\""), "payload=$payload")
        assertTrue(payload.contains("\"count_24h\":42"), "payload=$payload")
        assertTrue(payload.contains("\"algorithm\":\"sha256\""), "payload=$payload")
    }

    @Test
    fun `seal logs AUDIT_HEAD_SEALED audit event after upload`() {
        val scheduler = newScheduler()
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc()).thenReturn(headEvent())
        whenever(auditRepository.countSince(any())).thenReturn(7L)

        scheduler.seal()

        verify(auditService).log(
            action = eq("AUDIT_HEAD_SEALED"),
            actorId = isNull(),
            entityType = eq("audit_chain_head"),
            entityId = eq("11111111-1111-1111-1111-111111111111"),
            metadata = argThat { contains("\"head_hash\":\"abc123def456\"") && contains("\"count_24h\":7") },
            ipAddress = isNull(),
            userAgent = isNull(),
            reason = isNull(),
            requestId = isNull(),
        )
        assertEquals(1.0, meterRegistry.counter("audit.seal.success").count(), 0.01)
    }

    @Test
    fun `seal records failure metric on storage exception`() {
        val scheduler = newScheduler()
        whenever(auditRepository.findFirstByOrderByCreatedAtDescIdDesc()).thenReturn(headEvent())
        whenever(auditRepository.countSince(any())).thenReturn(0L)
        whenever(storageService.uploadObject(any(), any(), any())).thenThrow(RuntimeException("S3 down"))

        assertThrows(RuntimeException::class.java) { scheduler.seal() }
        assertEquals(1.0, meterRegistry.counter("audit.seal.failed", "reason", "upload").count(), 0.01)
    }
}
