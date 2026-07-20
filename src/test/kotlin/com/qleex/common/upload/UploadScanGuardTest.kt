package com.qleex.common.upload

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import java.util.UUID

class UploadScanGuardTest {

    private val auditService: AuditService = mock()
    private val actor = UUID.randomUUID()

    private fun guard(verdict: ScanVerdict, failClosed: Boolean = true): UploadScanGuard {
        val scanner = object : UploadScanner {
            override fun scan(bytes: ByteArray, context: String) = verdict
        }
        return UploadScanGuard(scanner, UploadScanProperties(enabled = true, failClosed = failClosed), auditService)
    }

    @Test
    fun `a clean upload passes`() {
        assertDoesNotThrow { guard(ScanVerdict.Clean).require(ByteArray(1), "client-import", actor) }
        verify(auditService, never()).log(
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `no scanner configured means the upload passes and nothing pretends otherwise`() {
        assertDoesNotThrow { guard(ScanVerdict.Skipped).require(ByteArray(1), "client-import", actor) }
        verify(auditService, never()).log(
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `an infected upload is rejected, named to the master, and audited`() {
        val ex = assertThrows<BusinessRuleException> {
            guard(ScanVerdict.Infected("Eicar-Test-Signature")).require(ByteArray(1), "client-import", actor)
        }

        // The master has to be able to act on this: which file, and what was found.
        assertTrue(ex.message!!.contains("Eicar-Test-Signature"), ex.message)
        // The file is never stored, so the audit row is the only trace that survives the request.
        verify(auditService).log(
            action = eq("UPLOAD_REJECTED_INFECTED"),
            actorId = eq(actor),
            entityType = eq("UPLOAD"),
            entityId = eq("client-import"),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = eq("Eicar-Test-Signature"),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `a silent scanner blocks the upload when fail-closed`() {
        val ex = assertThrows<BusinessRuleException> {
            guard(ScanVerdict.Unavailable("ConnectException")).require(ByteArray(1), "client-import", actor)
        }
        // Having told masters that files are checked, waving one through unchecked is the worse failure.
        assertEquals("Проверка файла временно недоступна — попробуйте через несколько минут", ex.message)
    }

    @Test
    fun `fail-open lets the upload through during a scanner outage`() {
        assertDoesNotThrow {
            guard(ScanVerdict.Unavailable("timeout"), failClosed = false)
                .require(ByteArray(1), "client-import", actor)
        }
    }
}
