package com.qleex.masters

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.validation.InnValidator
import com.qleex.masters.dto.DeclareTaxStatusDto
import com.qleex.masters.dto.MasterProfileDto
import com.qleex.masters.enums.TaxStatus
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.security.ClientIpResolver
import com.qleex.users.entity.User
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.MDC
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

/**
 * Master signup wizard step «выбор формы регистрации» (Sprint 4).
 *
 * Declares the master's tax status (НПД / ИП / ООО) and ИНН — required by
 * 422-ФЗ (НПД), ЗоЗПП ст.10 (pre-purchase disclosure of исполнитель identity),
 * and the booking pre-confirm screen.
 *
 * **Immutability**: once a master declares NPD/IP/OOO, they cannot self-change
 * it via this endpoint. Change requires admin approval (audit evidence for
 * tax disputes — налоговая опирается на исторические данные о статусе).
 */
@Service
class MasterTaxStatusService(
    private val masterProfileRepository: MasterProfileRepository,
    private val auditService: AuditService,
    private val clientIpResolver: ClientIpResolver,
    private val masterProfileService: MasterProfileService,
    private val innVerificationService: com.qleex.fns.InnVerificationService,
    private val clock: Clock,
) {

    /**
     * Declare tax status + ИНН. Throws if:
     * - master profile doesn't exist (run createProfile first)
     * - taxStatus already set (must use admin endpoint to change)
     * - taxStatus is NOT_SET (caller must pick a real form)
     * - ИНН checksum fails
     * - ИНН length doesn't match declared form (10 для OOO, 12 для NPD/IP)
     */
    @Transactional
    fun declareTaxStatus(
        user: User,
        dto: DeclareTaxStatusDto,
        request: HttpServletRequest?,
    ): MasterProfileDto {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден. Сначала создайте профиль.")

        if (dto.taxStatus == TaxStatus.NOT_SET) {
            throw BusinessRuleException("Выберите налоговую форму: НПД, ИП или ООО")
        }

        if (profile.taxStatus != TaxStatus.NOT_SET) {
            throw BusinessRuleException(
                "Налоговая форма уже задана. Изменение возможно только через обращение в поддержку.",
            )
        }

        InnValidator.validate(dto.inn)?.let { errorCode ->
            throw BusinessRuleException(
                when (errorCode) {
                    "INN_NOT_NUMERIC" -> "ИНН должен содержать только цифры"
                    "INN_BAD_LENGTH" -> "ИНН должен содержать 10 или 12 цифр"
                    "INN_BAD_CHECKSUM" -> "Неверная контрольная сумма ИНН — проверьте ввод"
                    else -> "ИНН не прошёл проверку"
                },
            )
        }

        val expectedLength = when (dto.taxStatus) {
            TaxStatus.OOO -> 10
            TaxStatus.NPD, TaxStatus.IP -> 12
            TaxStatus.NOT_SET -> error("unreachable — checked above")
        }
        if (dto.inn.length != expectedLength) {
            val formLabel = when (dto.taxStatus) {
                TaxStatus.OOO -> "юридического лица"
                TaxStatus.NPD -> "самозанятого"
                TaxStatus.IP -> "индивидуального предпринимателя"
                TaxStatus.NOT_SET -> error("unreachable")
            }
            throw BusinessRuleException(
                "ИНН для $formLabel должен содержать $expectedLength цифр",
            )
        }

        val now = Instant.now(clock)
        profile.taxStatus = dto.taxStatus
        profile.inn = dto.inn
        profile.taxStatusDeclaredAt = now
        // innVerifiedAt left null — filled async by DaData / npd.nalog.ru integration.
        masterProfileRepository.save(profile)

        auditService.log(
            action = "MASTER_TAX_STATUS_DECLARED",
            actorId = user.id,
            entityType = "MasterProfile",
            entityId = profile.id?.toString(),
            metadata = """{"taxStatus":"${dto.taxStatus.name}","innMasked":"${maskInn(dto.inn)}"}""",
            ipAddress = request?.let(clientIpResolver::resolve),
            userAgent = request?.getHeader("User-Agent")?.take(MAX_UA_LENGTH),
            requestId = MDC.get("requestId"),
        )

        // Phase A: kick off async ИНН verification through ФНС status endpoint.
        // For NPD masters this hits statusnpd.nalog.ru; for IP/OOO the
        // service no-ops until DaData adapter (Phase B) lands. Failures are
        // self-healing via InnVerificationRetryScheduler — caller path
        // remains unaffected.
        profile.id?.let { innVerificationService.verifyAsync(it) }

        return masterProfileService.getMyProfile(user)
    }

    /**
     * Mask ИНН for audit metadata: keep first 4 + last 2 digits, mask middle.
     * Full ИНН stays in DB column; audit log shows only the partial.
     */
    private fun maskInn(inn: String): String {
        if (inn.length < 6) return "***"
        return inn.take(4) + "*".repeat(inn.length - 6) + inn.takeLast(2)
    }

    private companion object {
        const val MAX_UA_LENGTH = 512
    }
}
