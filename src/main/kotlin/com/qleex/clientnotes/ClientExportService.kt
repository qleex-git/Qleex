package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.common.CsvSanitizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.MasterProfileService
import com.qleex.notifications.contact.PiiMasker
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

@Service
class ClientExportService(
    private val clientCrmAssembler: ClientCrmAssembler,
    private val masterProfileService: MasterProfileService,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val redisTemplate: StringRedisTemplate,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val clientVisitExportRepository: ClientVisitExportRepository,
) {
    companion object {
        // MASKED export row cap (kept at the old FREE level for the privacy/DB-load guard).
        const val MAX_ROWS = 500
        // T1.2 — FULL (unmasked) owner export must carry the master's WHOLE base ("no lock-in"), so a
        // much higher ceiling; bounded only to avoid a runaway query (a realistic base is well under).
        const val MAX_ROWS_FULL = 50_000
        val RATE_LIMIT_TTL: Duration = Duration.ofHours(1)
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

        /** Bounded like the client list — an export is a snapshot, not a streaming endpoint. */
        const val MAX_VISIT_ROWS = 100_000
        private const val COLUMN_WIDTH = 22 * 256

        val CLIENT_HEADERS = listOf(
            "Имя", "Телефон", "Email", "Теги", "Сегмент", "Визитов", "Последний визит", "ДР",
            "Рейтинг", "Заметка",
        )
        val VISIT_HEADERS = listOf("Клиент", "Дата", "Услуга", "Сумма")
    }

    /** Masked export (phone/email PII-masked) — the default, also used by non-owner-grade paths. */
    fun export(user: User): ByteArray = buildExport(user, masked = true)

    /**
     * Phase 4 — the same FULL export as an .xlsx workbook, with the visit history on its own sheet.
     *
     * Why a second format: RU Excel opens a `;`-CSV correctly only by luck of locale, and the master
     * is taking this file to another system or to their own bookkeeping. A workbook has no encoding
     * or delimiter to get wrong, and it can carry the history — which is the half of "no lock-in"
     * that a single flat CSV simply cannot express.
     */
    fun exportFullXlsx(user: User): ByteArray = buildXlsxExport(user)

    /**
     * T1.2 — FULL unmasked export of the master's OWN client base, for "no lock-in" (the master can
     * take their real client contacts). The controller gates this behind a step-up re-auth; here it is
     * additionally rate-limited (1/h) and AUDITED (a bulk-PII export is a sensitive, accountable event).
     */
    fun exportFull(user: User): ByteArray = buildExport(user, masked = false)

    private fun buildExport(user: User, masked: Boolean): ByteArray {
        val masterId = resolveMasterId(user)
        acquireExportSlot(masterId, masked)

        val clients = clientCrmAssembler.exportClientList(masterId, if (masked) MAX_ROWS else MAX_ROWS_FULL)
        val identitiesByUser = identitiesFor(clients.map { it.clientId })

        val sb = StringBuilder()
        sb.append('﻿') // BOM for Excel
        sb.appendLine("Имя;Телефон;Email;Теги;Сегмент;Визитов;Последний визит;ДР;Рейтинг;Заметка")

        for (client in clients) {
            val ids = identitiesByUser[client.clientId] ?: emptyList()
            val rawPhone = ids.firstOrNull { it.provider == AuthProvider.PHONE }?.providerUserId
            val rawEmail = ids.firstOrNull { it.provider == AuthProvider.EMAIL }?.providerUserId
            val phone = rawPhone?.let { if (masked) PiiMasker.maskPhone(it) else it } ?: ""
            val email = rawEmail?.let { if (masked) PiiMasker.maskEmail(it) else it } ?: ""
            val tags = client.tags.joinToString(", ")
            val segment = client.segment?.name ?: ""
            val lastVisit = client.lastVisitAt?.let { DATE_FORMAT.format(it.atZone(ZoneOffset.UTC).toLocalDate()) } ?: ""
            val birthday = client.birthday?.let { DATE_FORMAT.format(it) } ?: ""
            val rating = client.internalRating?.toString() ?: ""
            val note = client.note?.take(200) ?: ""
            val name = client.clientName ?: ""

            // CSV-injection-safe: every cell neutralized + properly quoted via CsvSanitizer.
            sb.appendLine(
                listOf(name, phone, email, tags, segment, client.totalVisits.toString(), lastVisit, birthday, rating, note)
                    .joinToString(";") { CsvSanitizer.field(it) },
            )
        }

        // The unmasked bulk-PII export is an accountable event → audit it (the masked path stays quiet).
        if (!masked) {
            auditService.log(
                "CLIENT_BASE_EXPORTED_FULL", user.id, "MASTER", masterId.toString(),
                objectMapper.writeValueAsString(mapOf("rows" to clients.size.toString())),
            )
        }

        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun buildXlsxExport(user: User): ByteArray {
        val masterId = resolveMasterId(user)
        // Shares the FULL bucket with the CSV variant on purpose: the format is a presentation
        // choice, not a second entitlement to bulk-export everyone's contacts.
        acquireExportSlot(masterId, masked = false)

        val clients = clientCrmAssembler.exportClientList(masterId, MAX_ROWS_FULL)
        val identitiesByUser = identitiesFor(clients.map { it.clientId })
        val nameById = clients.associate { it.clientId to (it.clientName ?: "") }
        val visits = clientVisitExportRepository.findVisitsForExport(masterId, MAX_VISIT_ROWS)

        val bytes = XSSFWorkbook().use { wb ->
            val bold = wb.createCellStyle().apply { setFont(wb.createFont().apply { this.bold = true }) }

            val sheet = wb.createSheet("Клиенты")
            writeRow(sheet, 0, CLIENT_HEADERS, bold)
            clients.forEachIndexed { i, client ->
                val ids = identitiesByUser[client.clientId] ?: emptyList()
                writeRow(
                    sheet, i + 1,
                    listOf(
                        client.clientName ?: "",
                        ids.firstOrNull { it.provider == AuthProvider.PHONE }?.providerUserId ?: "",
                        ids.firstOrNull { it.provider == AuthProvider.EMAIL }?.providerUserId ?: "",
                        client.tags.joinToString(", "),
                        client.segment?.name ?: "",
                        client.totalVisits.toString(),
                        client.lastVisitAt?.let { DATE_FORMAT.format(it.atZone(ZoneOffset.UTC).toLocalDate()) } ?: "",
                        client.birthday?.let { DATE_FORMAT.format(it) } ?: "",
                        client.internalRating?.toString() ?: "",
                        client.note?.take(200) ?: "",
                    ),
                    null,
                )
            }
            CLIENT_HEADERS.indices.forEach { sheet.setColumnWidth(it, COLUMN_WIDTH) }

            val visitSheet = wb.createSheet("Визиты")
            writeRow(visitSheet, 0, VISIT_HEADERS, bold)
            visits.forEachIndexed { i, v ->
                val clientId = v[0] as UUID
                val startsAt = Instant.ofEpochMilli((v[1] as Number).toLong())
                writeRow(
                    visitSheet, i + 1,
                    listOf(
                        nameById[clientId] ?: "",
                        DATE_FORMAT.format(startsAt.atZone(ZoneOffset.UTC).toLocalDate()),
                        v[2] as? String ?: "",
                        // Money is stored in kopecks; the export speaks rubles, like the rest of the API.
                        ((v[3] as Number).toLong() / 100).toString(),
                    ),
                    null,
                )
            }
            VISIT_HEADERS.indices.forEach { visitSheet.setColumnWidth(it, COLUMN_WIDTH) }

            ByteArrayOutputStream().use { out ->
                wb.write(out)
                out.toByteArray()
            }
        }

        auditService.log(
            "CLIENT_BASE_EXPORTED_FULL", user.id, "MASTER", masterId.toString(),
            objectMapper.writeValueAsString(
                mapOf("rows" to clients.size.toString(), "visits" to visits.size.toString(), "format" to "xlsx"),
            ),
        )
        return bytes
    }

    private fun writeRow(sheet: org.apache.poi.ss.usermodel.Sheet, index: Int, values: List<String>, style: org.apache.poi.ss.usermodel.CellStyle?) {
        val row = sheet.createRow(index)
        values.forEachIndexed { i, v ->
            row.createCell(i).apply {
                setCellValue(v)
                if (style != null) cellStyle = style
            }
        }
    }

    private fun resolveMasterId(user: User): UUID =
        requireNotNull(masterProfileService.getMasterProfileByUser(user).id)

    /** Separate buckets so the masked and the full quotas don't share. */
    private fun acquireExportSlot(masterId: UUID, masked: Boolean) {
        val key = if (masked) "client-export:$masterId" else "client-export-full:$masterId"
        if (redisTemplate.opsForValue().setIfAbsent(key, "1", RATE_LIMIT_TTL) != true) {
            throw BusinessRuleException("Экспорт доступен раз в час")
        }
    }

    private fun identitiesFor(clientIds: List<UUID>) =
        if (clientIds.isEmpty()) {
            emptyMap()
        } else {
            userAuthIdentityRepository.findAllByUserIdIn(clientIds).groupBy { it.user.id!! }
        }
}
