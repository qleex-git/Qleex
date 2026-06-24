package com.qleex.calendarsync

import com.qleex.audit.AuditService
import com.qleex.calendarsync.dto.CalendarSyncAccountDto
import com.qleex.calendarsync.dto.ConnectCalendarDto
import com.qleex.calendarsync.entity.CalendarSyncAccount
import com.qleex.calendarsync.enums.CalendarProvider
import com.qleex.calendarsync.enums.SyncAccountStatus
import com.qleex.calendarsync.enums.SyncDirection
import com.qleex.calendarsync.repository.CalendarSyncAccountRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.MasterProfileService
import com.qleex.masters.enums.TimeBlockSource
import com.qleex.masters.repository.MasterTimeBlockRepository
import com.qleex.users.entity.User
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * T2.2 — master-facing management of external-calendar connections: connect (credential encrypted +
 * validated by a first pull), list (never leaks the credential), disconnect (removes the account + its
 * synced blocks), and a manual sync trigger. PII-locality is derived from the provider at connect-time
 * via [CalendarPiiPolicy] and frozen on the row.
 */
@Service
class CalendarSyncService(
    private val masterProfileService: MasterProfileService,
    private val accountRepository: CalendarSyncAccountRepository,
    private val encryption: CalendarSyncEncryptionService,
    private val pullService: CalendarPullService,
    private val timeBlockRepository: MasterTimeBlockRepository,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
) {
    @Transactional
    fun connect(user: User, dto: ConnectCalendarDto): CalendarSyncAccountDto {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val masterProfileId = requireNotNull(profile.id) { "master profile lacks id" }

        if (dto.provider in CALDAV_PROVIDERS) {
            if (dto.caldavUrl.isNullOrBlank()) {
                throw BusinessRuleException("Для CalDAV-календаря нужен адрес коллекции (caldav_url)")
            }
            // SSRF guard: reject internal/loopback/metadata targets before we ever fetch the URL.
            // Returns the IDN-normalised host so we can pin the PII-locality decision to it below.
            val host = com.qleex.calendarsync.caldav.CalDavUrlGuard.validate(dto.caldavUrl)
            // 152-ФЗ: YANDEX_360 is the ONLY provider treated as RU_RESIDENT (→ may carry client PII on
            // push). Without this a master could pick provider=YANDEX_360 but point caldavUrl at a foreign
            // host and leak client name/phone abroad under an RU_RESIDENT locality. Pin it to a real
            // Yandex host; foreign providers stay FOREIGN regardless of host (no PII pushed).
            if (dto.provider == CalendarProvider.YANDEX_360 && !CalendarPiiPolicy.isYandexCalDavHost(host)) {
                throw BusinessRuleException("Для Яндекс 360 адрес CalDAV должен быть на caldav.yandex.ru")
            }
        }
        if (dto.provider == CalendarProvider.GOOGLE) {
            throw BusinessRuleException("Google-календарь пока не поддерживается (нужен OAuth) — используйте Яндекс 360 или Apple")
        }
        if (accountRepository.findByMasterIdAndProvider(masterProfileId, dto.provider) != null) {
            throw BusinessRuleException("Этот календарь уже подключён")
        }

        val account = CalendarSyncAccount(
            masterId = masterProfileId,
            provider = dto.provider,
            piiLocality = CalendarPiiPolicy.localityFor(dto.provider),
            direction = dto.direction,
            secretEncrypted = encryption.encrypt(dto.secret),
            caldavUrl = dto.caldavUrl,
            username = dto.username,
        )
        val saved = try {
            accountRepository.save(account)
        } catch (e: DataIntegrityViolationException) {
            throw BusinessRuleException("Этот календарь уже подключён")
        }

        // Validate by doing the first pull (PULL/BOTH). On bad credentials/URL the account is left in
        // ERROR with lastError set — the master sees it + can fix, rather than silently storing a dud.
        if (saved.direction != SyncDirection.PUSH) {
            pullService.syncAccount(saved)
        }

        auditService.log(
            "CALENDAR_SYNC_CONNECTED", user.id, "CALENDAR_SYNC_ACCOUNT", saved.id.toString(),
            objectMapper.writeValueAsString(mapOf("provider" to dto.provider.name, "direction" to dto.direction.name)),
        )
        return CalendarSyncAccountDto.from(saved)
    }

    @Transactional(readOnly = true)
    fun list(user: User): List<CalendarSyncAccountDto> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val masterProfileId = requireNotNull(profile.id) { "master profile lacks id" }
        return accountRepository.findAllByMasterId(masterProfileId).map { CalendarSyncAccountDto.from(it) }
    }

    @Transactional
    fun disconnect(user: User, accountId: UUID) {
        val (profile, account) = ownedAccount(user, accountId)
        accountRepository.delete(account)
        // Remove this master's externally-synced blocks. NOTE: blocks aren't linked to a specific
        // account, so with multiple pull-calendars this also clears the others' blocks — which the next
        // scheduled pull re-creates (self-healing). The common case is a single connected calendar.
        val synced = timeBlockRepository.findAllByMasterIdAndSource(
            requireNotNull(profile.id) { "master profile lacks id" }, TimeBlockSource.EXTERNAL_SYNC,
        )
        if (synced.isNotEmpty()) timeBlockRepository.deleteAll(synced)
        auditService.log("CALENDAR_SYNC_DISCONNECTED", user.id, "CALENDAR_SYNC_ACCOUNT", accountId.toString())
    }

    fun syncNow(user: User, accountId: UUID): PullOutcome {
        val (_, account) = ownedAccount(user, accountId)
        return pullService.syncAccount(account)
    }

    private fun ownedAccount(user: User, accountId: UUID): Pair<com.qleex.masters.entity.MasterProfile, CalendarSyncAccount> {
        val profile = masterProfileService.getMasterProfileByUser(user)
        val account = accountRepository.findById(accountId).orElseThrow { NotFoundException("Календарь не найден") }
        if (account.masterId != profile.id) throw AccessDeniedException("Это не ваш календарь")
        return profile to account
    }

    companion object {
        private val CALDAV_PROVIDERS = setOf(
            CalendarProvider.YANDEX_360,
            CalendarProvider.APPLE_ICLOUD,
            CalendarProvider.GENERIC_CALDAV,
        )
    }
}
