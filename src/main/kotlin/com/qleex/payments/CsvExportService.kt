package com.qleex.payments

import com.qleex.audit.AuditService
import com.qleex.common.CsvSanitizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.common.time.safeZoneId
import com.qleex.payments.repository.CsvExportProjection
import com.qleex.payments.repository.PaymentRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.UUID

@Service
class CsvExportService(
    private val paymentRepository: PaymentRepository,
    private val userRepository: UserRepository,
    private val auditService: AuditService,
    private val objectMapper: tools.jackson.databind.ObjectMapper,
    private val clock: Clock,
) {

    fun export(user: User, masterId: UUID, from: Instant, to: Instant, timezone: String): ByteArray {
        reserveExportSlot(user)
        val rows = paymentRepository.findCsvExportData(masterId, from, to)
        val csv = buildCsv(rows, timezone)
        auditService.log(
            action = "EARNINGS_EXPORT",
            actorId = user.id,
            entityType = "EARNINGS",
            entityId = masterId.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("rows" to rows.size)),
        )
        return csv
    }

    @Transactional
    fun reserveExportSlot(user: User) {
        val fresh = userRepository.findByIdForUpdate(user.id!!)
            ?: throw NotFoundException("Пользователь не найден")
        val now = Instant.now(clock)
        val cooldownUntil = fresh.lastEarningsExportAt?.plus(Duration.ofHours(1))
        if (cooldownUntil != null && now.isBefore(cooldownUntil)) {
            throw BusinessRuleException(
                "Экспорт доступен не чаще одного раза в час",
                ErrorCode.EARNINGS_EXPORT_RATE_LIMITED,
                mapOf("nextAvailableAt" to cooldownUntil.toString()),
            )
        }
        fresh.lastEarningsExportAt = now
        userRepository.save(fresh)
    }

    internal fun buildCsv(rows: List<CsvExportProjection>, timezone: String): ByteArray {
        val zone = safeZoneId(timezone)
        val dateFmt = DateTimeFormatter.ofPattern("dd.MM.yyyy")
        val sb = StringBuilder()
        sb.append('\uFEFF') // BOM for Excel
        sb.appendLine("Дата;Услуга;Клиент;Сумма (₽);Комиссия (₽);К выплате (₽)")
        for (row in rows) {
            val date = row.getUpdatedAt().atZone(zone).format(dateFmt)
            val client = maskClientName(row.getClientName())
            // CSV-injection-safe: service names (master-controlled) and client name pass through
            // CsvSanitizer, which neutralizes a leading = + - @ and quotes the delimiter.
            sb.appendLine(
                listOf(
                    date, row.getServiceNames(), client,
                    (row.getAmountKopecks() / 100).toString(),
                    (row.getPlatformFeeKopecks() / 100).toString(),
                    (row.getMasterPayoutKopecks() / 100).toString(),
                ).joinToString(";") { CsvSanitizer.field(it) },
            )
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    companion object {
        fun maskClientName(name: String?): String {
            val trimmed = name?.trim() ?: return "Клиент"
            if (trimmed.isEmpty()) return "Клиент"
            val parts = trimmed.split("\\s+".toRegex())
            val first = parts[0]
            return if (parts.size > 1 && parts[1].isNotEmpty()) "$first ${parts[1][0]}." else first
        }
    }
}
