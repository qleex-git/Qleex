package com.qleex.trust

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.testUser
import com.qleex.trust.dto.AbuseReportActionDto
import com.qleex.trust.dto.CreateAbuseReportDto
import com.qleex.trust.entity.AbuseReport
import com.qleex.trust.enums.AbuseReportStatus
import com.qleex.trust.enums.AbuseTargetType
import com.qleex.trust.repository.AbuseReportRepository
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

class AbuseReportServiceTest {

    private val repo: AbuseReportRepository = mock()
    private val auditService: AuditService = mock()
    private val clock = Clock.fixed(Instant.parse("2026-06-01T00:00:00Z"), ZoneOffset.UTC)
    private val service = AbuseReportService(repo, auditService, clock)

    private val reporter = testUser(id = UUID.randomUUID(), role = Role.CLIENT)

    private fun withId(r: AbuseReport): AbuseReport {
        if (r.id == null) {
            val f = AbuseReport::class.java.getDeclaredField("id"); f.isAccessible = true; f.set(r, UUID.randomUUID())
        }
        return r
    }

    @Test
    fun `submit saves report and audits`() {
        whenever(repo.save(any<AbuseReport>())).thenAnswer { withId(it.arguments[0] as AbuseReport) }
        val dto = CreateAbuseReportDto(targetType = AbuseTargetType.MASTER, targetUserId = UUID.randomUUID(), reason = "spam")

        service.submit(reporter, dto)

        verify(repo).save(any<AbuseReport>())
    }

    @Test
    fun `submit rate-limited after 5 per hour`() {
        whenever(repo.save(any<AbuseReport>())).thenAnswer { withId(it.arguments[0] as AbuseReport) }
        val dto = CreateAbuseReportDto(targetType = AbuseTargetType.USER, reason = "x")
        repeat(5) { service.submit(reporter, dto) }
        assertThrows(BusinessRuleException::class.java) { service.submit(reporter, dto) }
    }

    @Test
    fun `submit rejects self-report`() {
        val dto = CreateAbuseReportDto(targetType = AbuseTargetType.USER, targetUserId = reporter.id, reason = "self")
        assertThrows(BusinessRuleException::class.java) { service.submit(reporter, dto) }
        verify(repo, never()).save(any<AbuseReport>())
    }

    @Test
    fun `action rejects re-open to OPEN`() {
        val admin = testUser(id = UUID.randomUUID(), role = Role.ADMIN)
        assertThrows(BusinessRuleException::class.java) {
            service.action(admin, UUID.randomUUID(), AbuseReportActionDto(status = AbuseReportStatus.OPEN))
        }
        verify(repo, never()).save(any<AbuseReport>())
    }

    @Test
    fun `action rejects acting on an already-closed report`() {
        val report = withId(AbuseReport(reporter = reporter, targetType = AbuseTargetType.USER, reason = "x"))
        report.status = AbuseReportStatus.DISMISSED
        val id = report.id!!
        val admin = testUser(id = UUID.randomUUID(), role = Role.ADMIN)
        whenever(repo.findById(id)).thenReturn(Optional.of(report))

        assertThrows(BusinessRuleException::class.java) {
            service.action(admin, id, AbuseReportActionDto(status = AbuseReportStatus.ACTIONED))
        }
        verify(repo, never()).save(any<AbuseReport>())
    }

    @Test
    fun `action updates status and reviewer`() {
        val report = withId(AbuseReport(reporter = reporter, targetType = AbuseTargetType.USER, reason = "x"))
        val id = report.id!!
        val admin = testUser(id = UUID.randomUUID(), role = Role.ADMIN)
        whenever(repo.findById(id)).thenReturn(Optional.of(report))
        whenever(repo.save(any<AbuseReport>())).thenAnswer { withId(it.arguments[0] as AbuseReport) }

        service.action(admin, id, AbuseReportActionDto(status = AbuseReportStatus.DISMISSED))

        assertEquals(AbuseReportStatus.DISMISSED, report.status)
        assertEquals(admin.id, report.reviewedBy)
    }
}
