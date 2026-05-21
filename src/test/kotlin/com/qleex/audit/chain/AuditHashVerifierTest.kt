package com.qleex.audit.chain

import com.qleex.audit.AuditRepository
import com.qleex.audit.AuditService
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import tools.jackson.databind.json.JsonMapper

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AuditHashVerifierTest {

    @Mock lateinit var auditRepository: AuditRepository

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var executor: ScheduledJobExecutor

    private val meterRegistry = SimpleMeterRegistry()
    private val objectMapper = JsonMapper.builder().build()

    private fun newVerifier(enabled: Boolean = true): AuditHashVerifier {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        return AuditHashVerifier(
            auditRepository, auditService, executor, meterRegistry, objectMapper,
            verifyEnabled = enabled,
            verifyMaxRows = 10000,
            // M17 — Tests use the single-shot path; threshold set to a huge
            // value so existing tests never accidentally hit the chunked
            // branch. A separate test covers the chunked invocation
            // explicitly.
            chunkedThreshold = Long.MAX_VALUE,
            chunkSize = 100_000L,
        )
    }

    @Test
    fun `verifier disabled by flag does nothing`() {
        val verifier = newVerifier(enabled = false)

        verifier.verify()

        verifyNoInteractions(auditRepository, auditService)
    }

    @Test
    fun `clean chain emits clean counter and INFO log only`() {
        val verifier = newVerifier()
        whenever(auditRepository.findTamperedEvents(any())).thenReturn(emptyList())

        verifier.verify()

        verify(auditRepository).findTamperedEvents(any())
        verifyNoInteractions(auditService) // no AUDIT_CHAIN_TAMPERED
        assertEquals(1.0, meterRegistry.counter("audit.chain.verified.clean").count(), 0.01)
    }

    @Test
    fun `tampered current_hash mismatch increments counter and logs audit event`() {
        val verifier = newVerifier()
        whenever(auditRepository.findTamperedEvents(any())).thenReturn(
            listOf(
                arrayOf<Any?>(
                    "11111111-1111-1111-1111-111111111111",
                    "expected-curr-hash", "stored-DIFFERENT-curr-hash",
                    "expected-prev", "expected-prev",
                ),
            )
        )

        verifier.verify()

        assertEquals(
            1.0,
            meterRegistry.counter("audit.chain.tampered", "reason", "current_hash_mismatch").count(),
            0.01,
        )
        verify(auditService).log(
            action = eq("AUDIT_CHAIN_TAMPERED"),
            actorId = isNull(),
            entityType = isNull(),
            entityId = isNull(),
            metadata = argThat { contains("\"tampered_count\":1") },
            ipAddress = isNull(),
            userAgent = isNull(),
            reason = isNull(),
            requestId = isNull(),
        )
    }

    @Test
    fun `tampered prev_hash mismatch maps to prev_hash_mismatch reason`() {
        val verifier = newVerifier()
        whenever(auditRepository.findTamperedEvents(any())).thenReturn(
            listOf(
                arrayOf<Any?>(
                    "22222222-2222-2222-2222-222222222222",
                    "matching-curr", "matching-curr",
                    "expected-prev", "stored-DIFFERENT-prev",
                ),
            )
        )

        verifier.verify()

        assertEquals(
            1.0,
            meterRegistry.counter("audit.chain.tampered", "reason", "prev_hash_mismatch").count(),
            0.01,
        )
    }

    @Test
    fun `multiple tampered events all logged + AUDIT_CHAIN_TAMPERED contains count`() {
        val verifier = newVerifier()
        val tampered = (1..5).map { i ->
            arrayOf<Any?>(
                "00000000-0000-0000-0000-00000000000$i",
                "expected", "stored-different-$i",
                "p", "p",
            )
        }
        whenever(auditRepository.findTamperedEvents(any())).thenReturn(tampered)

        verifier.verify()

        assertEquals(
            5.0,
            meterRegistry.counter("audit.chain.tampered", "reason", "current_hash_mismatch").count(),
            0.01,
        )
        verify(auditService).log(
            action = eq("AUDIT_CHAIN_TAMPERED"),
            actorId = isNull(),
            entityType = isNull(),
            entityId = isNull(),
            metadata = argThat { contains("\"tampered_count\":5") },
            ipAddress = isNull(),
            userAgent = isNull(),
            reason = isNull(),
            requestId = isNull(),
        )
    }
}
