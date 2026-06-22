package com.qleex.salons

import com.qleex.clientnotes.ClientCrmAssembler
import com.qleex.common.CsvSanitizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.notifications.contact.PiiMasker
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Salon-scoped CSV export. Mirrors [com.qleex.clientnotes.ClientExportService]
 * but resolves the client set across all active salon masters instead of a
 * single master profile, so salon owners can export the full client book.
 *
 * Auth: caller must own a salon. Rate-limited to one export per hour per salon
 * through Redis. Row cap [MAX_ROWS] applies uniformly — the premium tier that
 * previously unlocked a higher cap has been removed.
 *
 * PII is masked the same way as the individual-master export (phone via
 * [PiiMasker.maskPhone], email via [PiiMasker.maskEmail]).
 */
@Service
class SalonClientExportService(
    private val salonRepository: SalonRepository,
    private val salonMasterRepository: SalonMasterRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val clientCrmAssembler: ClientCrmAssembler,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val redisTemplate: StringRedisTemplate,
) {
    companion object {
        // Row cap is uniform now (premium tier removed). Keeping the ceiling at the
        // old FREE level preserves the existing privacy/DB-load guard.
        const val MAX_ROWS = 500
        val RATE_LIMIT_TTL: Duration = Duration.ofHours(1)
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    }

    fun export(user: User): ByteArray {
        val salon = salonRepository.findByOwnerId(user.id!!)
            ?: throw NotFoundException("Салон не найден")
        val ownerProfile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль владельца салона не найден")
        val ownerMasterId = ownerProfile.id!!
        val salonId = salon.id!!

        // Rate limit keyed by salon (not master) so a salon with multiple admins
        // shares the hourly quota. Uses the same Redis pattern as individual export.
        val key = "salon-client-export:$salonId"
        val allowed = redisTemplate.opsForValue().setIfAbsent(key, "1", RATE_LIMIT_TTL)
        if (allowed != true) throw BusinessRuleException("Экспорт доступен раз в час")

        val salonMasterIds = salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)
            .mapNotNull { it.id }

        val clients = clientCrmAssembler.exportClientListForSalon(ownerMasterId, salonMasterIds, MAX_ROWS)

        val identitiesByUser = if (clients.isNotEmpty()) {
            userAuthIdentityRepository.findAllByUserIdIn(clients.map { it.clientId }).groupBy { it.user.id!! }
        } else {
            emptyMap()
        }

        val sb = StringBuilder()
        sb.append('\uFEFF') // BOM for Excel
        sb.appendLine("Имя;Телефон;Email;Теги;Сегмент;Визитов;Последний визит;ДР;Рейтинг;Заметка")

        for (client in clients) {
            val ids = identitiesByUser[client.clientId] ?: emptyList()
            val phone = ids.firstOrNull { it.provider == AuthProvider.PHONE }?.providerUserId?.let { PiiMasker.maskPhone(it) } ?: ""
            val email = ids.firstOrNull { it.provider == AuthProvider.EMAIL }?.providerUserId?.let { PiiMasker.maskEmail(it) } ?: ""
            val tags = client.tags.joinToString(", ")
            val segment = client.segment?.name ?: ""
            val lastVisit = client.lastVisitAt?.let { DATE_FORMAT.format(it.atZone(ZoneOffset.UTC).toLocalDate()) } ?: ""
            val birthday = client.birthday?.let { DATE_FORMAT.format(it) } ?: ""
            val rating = client.internalRating?.toString() ?: ""
            val note = client.note?.take(200) ?: ""
            val name = client.clientName ?: ""

            // CSV-injection-safe: every cell neutralized + properly quoted via CsvSanitizer. The old
            // lossy ';'→',' / '\n'→' ' munging is dropped — quoting preserves the data losslessly.
            sb.appendLine(
                listOf(name, phone, email, tags, segment, client.totalVisits.toString(), lastVisit, birthday, rating, note)
                    .joinToString(";") { CsvSanitizer.field(it) },
            )
        }

        return sb.toString().toByteArray(Charsets.UTF_8)
    }
}
