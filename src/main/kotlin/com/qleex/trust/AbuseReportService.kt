package com.qleex.trust

import com.github.benmanes.caffeine.cache.Caffeine
import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.trust.dto.AbuseReportActionDto
import com.qleex.trust.dto.AbuseReportDto
import com.qleex.trust.dto.AbuseReportPageDto
import com.qleex.trust.dto.CreateAbuseReportDto
import com.qleex.trust.entity.AbuseReport
import com.qleex.trust.enums.AbuseReportStatus
import com.qleex.trust.repository.AbuseReportRepository
import com.qleex.users.entity.User
import io.github.bucket4j.Bandwidth
import io.github.bucket4j.Bucket
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Service
class AbuseReportService(
    private val abuseReportRepository: AbuseReportRepository,
    private val auditService: AuditService,
    private val clock: Clock,
) {
    // Per-reporter rate limit: 5 reports / hour (mirrors SupportTicketService buckets).
    private val buckets = Caffeine.newBuilder()
        .expireAfterAccess(Duration.ofHours(2))
        .maximumSize(50_000)
        .build<UUID, Bucket>()

    @Transactional
    fun submit(reporter: User, dto: CreateAbuseReportDto): AbuseReportDto {
        val reporterId = requireNotNull(reporter.id) { "Authenticated reporter must have a persisted id" }
        if (dto.targetUserId != null && dto.targetUserId == reporterId) {
            throw BusinessRuleException("Нельзя отправить жалобу на самого себя")
        }
        val bucket = buckets.get(reporterId) {
            Bucket.builder().addLimit(Bandwidth.builder().capacity(5).refillGreedy(5, Duration.ofHours(1)).build()).build()
        }
        if (!bucket.tryConsume(1)) throw BusinessRuleException("Слишком много жалоб, попробуйте позже")

        val saved = abuseReportRepository.save(
            AbuseReport(
                reporter = reporter, targetUserId = dto.targetUserId, targetType = dto.targetType,
                contextId = dto.contextId, reason = dto.reason, createdAt = Instant.now(clock),
            ),
        )
        auditService.log("ABUSE_REPORT_SUBMITTED", reporter.id, "ABUSE_REPORT", saved.id.toString())
        return AbuseReportDto.from(saved)
    }

    @Transactional(readOnly = true)
    fun list(status: AbuseReportStatus?, page: Int, size: Int): AbuseReportPageDto {
        val pageable = PageRequest.of(page, size.coerceIn(1, 100))
        val result = if (status != null) {
            abuseReportRepository.findByStatusOrderByCreatedAtDesc(status, pageable)
        } else {
            abuseReportRepository.findAllByOrderByCreatedAtDesc(pageable)
        }
        return AbuseReportPageDto(
            items = result.content.map { AbuseReportDto.from(it) },
            totalElements = result.totalElements, page = page, size = pageable.pageSize,
        )
    }

    @Transactional
    fun action(admin: User, reportId: UUID, dto: AbuseReportActionDto): AbuseReportDto {
        // Reviewer-driven transitions only move a report toward a terminal/triage state.
        // Re-opening (→ OPEN) or re-touching an already-closed report would silently rewrite
        // the recorded decision + its actor, so both are rejected; the audit row records the
        // resulting status so the transition is traceable.
        if (dto.status == AbuseReportStatus.OPEN) {
            throw BusinessRuleException("Нельзя вернуть жалобу в статус OPEN")
        }
        val report = abuseReportRepository.findById(reportId).orElseThrow { NotFoundException("Жалоба не найдена") }
        if (report.status == AbuseReportStatus.ACTIONED || report.status == AbuseReportStatus.DISMISSED) {
            throw BusinessRuleException("Жалоба уже закрыта — повторное действие не допускается")
        }
        report.status = dto.status
        report.reviewedBy = admin.id
        report.reviewedAt = Instant.now(clock)
        abuseReportRepository.save(report)
        auditService.log("ABUSE_REPORT_ACTIONED", admin.id, "ABUSE_REPORT", reportId.toString(), metadata = dto.status.name)
        return AbuseReportDto.from(report)
    }

    @Transactional(readOnly = true)
    fun openCount(): Long = abuseReportRepository.countByStatus(AbuseReportStatus.OPEN)
}
