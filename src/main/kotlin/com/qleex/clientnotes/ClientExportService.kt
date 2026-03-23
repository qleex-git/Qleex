package com.qleex.clientnotes

import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.MasterProfileService
import com.qleex.notifications.contact.PiiMasker
import com.qleex.subscriptions.SubscriptionService
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Service
class ClientExportService(
    private val clientCrmAssembler: ClientCrmAssembler,
    private val masterProfileService: MasterProfileService,
    private val subscriptionService: SubscriptionService,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val redisTemplate: StringRedisTemplate,
) {
    companion object {
        const val MAX_ROWS_PREMIUM = 5000
        const val MAX_ROWS_FREE = 500
        val RATE_LIMIT_TTL: Duration = Duration.ofHours(1)
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    }

    fun export(user: User): ByteArray {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val masterId = profile.id!!

        // Rate limit
        val key = "client-export:$masterId"
        val allowed = redisTemplate.opsForValue().setIfAbsent(key, "1", RATE_LIMIT_TTL)
        if (allowed != true) throw BusinessRuleException("Экспорт доступен раз в час")

        val cap = if (subscriptionService.isPremiumMaster(masterId)) MAX_ROWS_PREMIUM else MAX_ROWS_FREE

        // Load clients via CRM assembler
        val clients = clientCrmAssembler.exportClientList(masterId, cap)

        // Load identities for masking
        val clientIds = clients.map { it.clientId }
        val identitiesByUser = if (clientIds.isNotEmpty()) {
            userAuthIdentityRepository.findAllByUserIdIn(clientIds).groupBy { it.user.id!! }
        } else {
            emptyMap()
        }

        // Build CSV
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
            val note = client.note?.take(200)?.replace(";", ",")?.replace("\n", " ") ?: ""
            val name = (client.clientName ?: "").replace(";", ",")

            sb.appendLine("$name;$phone;$email;$tags;$segment;${client.totalVisits};$lastVisit;$birthday;$rating;$note")
        }

        return sb.toString().toByteArray(Charsets.UTF_8)
    }
}
