package com.qleex.fns

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.fns.dto.FnsBindIntentResponse
import com.qleex.fns.dto.FnsPartnerStatusDto
import com.qleex.masters.enums.TaxStatus
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.security.ClientIpResolver
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

/**
 * Orchestrator for ФНС НПД partner integration.
 *
 * Pre-condition: master has declared tax_status = NPD via MasterTaxStatusService.
 * The бинд flow is then:
 *
 *   1. Master clicks «Подключить «Мой налог»» on dashboard
 *      → POST /api/v1/app/masters/me/fns/bind/intent
 *      → service writes fnsBindStatus = PENDING, fnsBindIntentAt = now,
 *        returns step-by-step instruction set + (when KPE cert is configured)
 *        FNS request_id from PostBindPartnerWithInnRequest
 *
 *   2. Master opens «Мой налог» mobile app (or web cabinet) →
 *      Прочее → Партнёры → Подключить → выбирает Qleex.
 *
 *   3. FnsNpdPartnerScheduler polls every 5 minutes:
 *      - GetBindPartnerStatusRequest(requestId) for each PENDING master
 *      - GetNewlyUnboundTaxpayersRequest for revocation detection
 *      - On COMPLETED → fnsBindStatus = BOUND, persist granted permissions
 *      - On stale intent (older than properties.bindIntentExpiryHours) → FAILED
 *
 *   4. Once BOUND, BookingService can fire FnsNpdPartnerService.registerIncome
 *      to issue чек on master's behalf when client pays.
 *
 * Until FNS issues the КТИР+КПЭ certificates, the partner-API methods
 * (registerIncome, cancelReceipt, queryStatus) throw BusinessRuleException
 * with «Подключение к ФНС находится в стадии активации». The bind-intent
 * flow can be exercised in stub mode for UI testing.
 */
@Service
class FnsNpdPartnerService(
    private val masterProfileRepository: MasterProfileRepository,
    private val auditService: AuditService,
    private val clientIpResolver: ClientIpResolver,
    private val properties: FnsNpdProperties,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(FnsNpdPartnerService::class.java)

    /**
     * Master clicks «Подключить «Мой налог»» — start the bind flow.
     *
     * Returns step-by-step instructions for the master to complete the
     * grant in their «Мой налог» app. There is **no programmatic deeplink**
     * that opens the consent screen pre-filled — this is a documented FNS
     * limitation and is the same UX every platform partner uses
     * (Profi.ru, YouDo, Yandex Pro all show step-by-step screenshots).
     */
    @Transactional
    fun startBindIntent(user: User, request: HttpServletRequest?): FnsBindIntentResponse {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        if (profile.taxStatus != TaxStatus.NPD) {
            throw BusinessRuleException(
                "Подключение «Мой налог» доступно только мастерам со статусом самозанятого (НПД).",
            )
        }

        val inn = profile.inn
            ?: throw BusinessRuleException("Сначала укажите ИНН в форме регистрации мастера")

        if (profile.fnsBindStatus == FnsBindStatus.BOUND) {
            throw BusinessRuleException("Партнёрство с ФНС уже активно")
        }

        val now = Instant.now(clock)
        profile.fnsBindStatus = FnsBindStatus.PENDING
        profile.fnsBindIntentAt = now
        profile.fnsRevokedAt = null

        // When КПЭ-cert is configured, this is where we'd call
        // PostBindPartnerWithInnRequest and persist the returned requestId.
        // Stub mode just sets the intent timestamp.
        if (properties.isPartnerCertConfigured()) {
            log.warn(
                "FNS partner cert configured but SOAP client not yet wired — " +
                    "PostBindPartnerWithInnRequest skipped (TODO finalise CXF integration).",
            )
            // profile.fnsRequestId = soapClient.requestBind(inn, FnsPermission.DEFAULT_PLATFORM_REQUEST)
        } else {
            log.debug("FNS partner cert not configured — stub mode for ИНН {}", maskInn(inn))
        }

        masterProfileRepository.save(profile)

        auditService.log(
            action = "FNS_BIND_REQUESTED",
            actorId = user.id,
            entityType = "MasterProfile",
            entityId = profile.id?.toString(),
            metadata = """{"innMasked":"${maskInn(inn)}","status":"PENDING"}""",
            ipAddress = request?.let(clientIpResolver::resolve),
            userAgent = request?.getHeader("User-Agent")?.take(MAX_UA_LENGTH),
            requestId = MDC.get("requestId"),
        )

        return FnsBindIntentResponse(
            status = FnsBindStatus.PENDING,
            partnerName = "Qleex",
            partnerInn = properties.partnerInn ?: "(будет указан после регистрации ООО Qleex)",
            instructions = buildInstructions(),
            requestedPermissions = FnsPermission.DEFAULT_PLATFORM_REQUEST.map { it.name },
            expiresAt = now.plusSeconds(properties.bindIntentExpiryHours * 3600L),
            ready = properties.isPartnerCertConfigured(),
        )
    }

    /**
     * Read current FNS partnership status for the master's dashboard card.
     */
    fun status(user: User): FnsPartnerStatusDto {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        return FnsPartnerStatusDto(
            status = profile.fnsBindStatus,
            boundAt = profile.fnsBoundAt,
            revokedAt = profile.fnsRevokedAt,
            grantedPermissions = profile.fnsGrantedPermissions ?: emptyList(),
            lastVerifiedAt = profile.fnsLastVerifiedAt,
            bindIntentAt = profile.fnsBindIntentAt,
            partnerCertConfigured = properties.isPartnerCertConfigured(),
        )
    }

    /**
     * Master cancels the pending bind intent (e.g. they decided not to
     * follow through). Idempotent — also valid for already-BOUND masters
     * who want to detach (which marks REVOKED + emits an audit event;
     * the actual unbind on FNS side requires the SOAP unbind call).
     */
    @Transactional
    fun cancelBind(user: User, request: HttpServletRequest?): FnsPartnerStatusDto {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")

        val now = Instant.now(clock)
        val previousStatus = profile.fnsBindStatus

        when (previousStatus) {
            FnsBindStatus.PENDING -> {
                profile.fnsBindStatus = FnsBindStatus.NOT_BOUND
                profile.fnsBindIntentAt = null
                profile.fnsRequestId = null
            }
            FnsBindStatus.BOUND -> {
                profile.fnsBindStatus = FnsBindStatus.REVOKED
                profile.fnsRevokedAt = now
                // SOAP unbind call would go here when cert is wired.
            }
            FnsBindStatus.NOT_BOUND, FnsBindStatus.REVOKED, FnsBindStatus.FAILED -> {
                // No-op — already in a terminal/idle state.
                return status(user)
            }
        }

        masterProfileRepository.save(profile)

        auditService.log(
            action = "FNS_BIND_CANCELLED",
            actorId = user.id,
            entityType = "MasterProfile",
            entityId = profile.id?.toString(),
            metadata = """{"previousStatus":"${previousStatus.name}"}""",
            ipAddress = request?.let(clientIpResolver::resolve),
            userAgent = request?.getHeader("User-Agent")?.take(MAX_UA_LENGTH),
            requestId = MDC.get("requestId"),
        )

        return status(user)
    }

    private fun buildInstructions(): List<String> = listOf(
        "Откройте приложение «Мой налог» на телефоне (или личный кабинет lknpd.nalog.ru)",
        "Перейдите в раздел «Прочее» → «Партнёры»",
        "Нажмите «Добавить партнёра» и выберите Qleex в списке (или найдите по ИНН)",
        "Подтвердите запрашиваемые разрешения: регистрация дохода, отмена чеков, чтение истории",
        "Вернитесь в Qleex — статус обновится автоматически в течение нескольких минут",
    )

    private fun maskInn(inn: String): String =
        if (inn.length >= 6) inn.take(4) + "*".repeat(inn.length - 6) + inn.takeLast(2)
        else "*".repeat(inn.length)

    private companion object {
        const val MAX_UA_LENGTH = 512
    }
}
