package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.common.CsvSanitizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.MasterProfileService
import com.qleex.notifications.contact.PiiMasker
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Service
class ClientExportService(
    private val clientCrmAssembler: ClientCrmAssembler,
    private val masterProfileService: MasterProfileService,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val redisTemplate: StringRedisTemplate,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
) {
    companion object {
        // MASKED export row cap (kept at the old FREE level for the privacy/DB-load guard).
        const val MAX_ROWS = 500
        // T1.2 — FULL (unmasked) owner export must carry the master's WHOLE base ("no lock-in"), so a
        // much higher ceiling; bounded only to avoid a runaway query (a realistic base is well under).
        const val MAX_ROWS_FULL = 50_000
        val RATE_LIMIT_TTL: Duration = Duration.ofHours(1)
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    }

    /** Masked export (phone/email PII-masked) — the default, also used by non-owner-grade paths. */
    fun export(user: User): ByteArray = buildExport(user, masked = true)

    /**
     * T1.2 — FULL unmasked export of the master's OWN client base, for "no lock-in" (the master can
     * take their real client contacts). The controller gates this behind a step-up re-auth; here it is
     * additionally rate-limited (1/h) and AUDITED (a bulk-PII export is a sensitive, accountable event).
     */
    fun exportFull(user: User): ByteArray = buildExport(user, masked = false)

    private fun buildExport(user: User, masked: Boolean): ByteArray {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val masterId = profile.id!!

        // Rate limit (separate buckets so the masked + full quotas don't share).
        val key = if (masked) "client-export:$masterId" else "client-export-full:$masterId"
        if (redisTemplate.opsForValue().setIfAbsent(key, "1", RATE_LIMIT_TTL) != true) {
            throw BusinessRuleException("Экспорт доступен раз в час")
        }

        val clients = clientCrmAssembler.exportClientList(masterId, if (masked) MAX_ROWS else MAX_ROWS_FULL)

        val clientIds = clients.map { it.clientId }
        val identitiesByUser = if (clientIds.isNotEmpty()) {
            userAuthIdentityRepository.findAllByUserIdIn(clientIds).groupBy { it.user.id!! }
        } else {
            emptyMap()
        }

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
}
