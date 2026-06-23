package com.qleex.packages

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.MasterProfileService
import com.qleex.packages.dto.ClientPackageDto
import com.qleex.packages.entity.ClientPackage
import com.qleex.packages.repository.ClientPackageRepository
import com.qleex.packages.repository.ServicePackageRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Tier 2 #8 «Абонементы» — the rail-independent enabler. A master issues one of their packages to one
 * of their existing clients WITHOUT an online payment (a cash / off-platform abonement). The resulting
 * ACTIVE [ClientPackage] is identical to a purchased one, so it redeems at booking through the
 * already-built BookingFundingResolver and expires via PackageExpiryScheduler. Gated by
 * `app.packages.manual-issue.enabled` (404 when off) — separate from `payments.enabled` on purpose.
 */
@Service
class PackageIssueService(
    private val servicePackageRepository: ServicePackageRepository,
    private val clientPackageRepository: ClientPackageRepository,
    private val masterProfileService: MasterProfileService,
    private val bookingRepository: BookingRepository,
    private val userRepository: UserRepository,
    private val auditService: AuditService,
    private val properties: PackagesProperties,
    private val clock: Clock,
) {
    @Transactional
    fun issuePackage(masterUser: User, packageId: UUID, clientId: UUID): ClientPackageDto {
        if (!properties.manualIssueEnabled) throw NotFoundException("Выдача абонементов недоступна")

        val profile = masterProfileService.getMasterProfileByUser(masterUser)
        val masterId = requireNotNull(profile.id)

        // Own package only — never issue (or even reveal) another master's package.
        val pkg = servicePackageRepository.findById(packageId).orElse(null)?.takeIf { it.master.id == masterId }
            ?: throw NotFoundException("Пакет не найден")
        if (!pkg.isActive) throw BusinessRuleException("Пакет недоступен")

        // Own client only — issuing creates real redeemable value, so require a REAL relationship:
        // ≥1 non-cancelled booking together. A CANCELLED-only booking is not enough (tighter than the
        // metadata-only reliability/lookup gates, because this grants money's worth).
        if (!bookingRepository.existsByMasterIdAndClientIdAndStatusNot(masterId, clientId, BookingStatus.CANCELLED)) {
            throw NotFoundException("Клиент не найден")
        }
        val client = userRepository.findById(clientId).orElseThrow { NotFoundException("Клиент не найден") }

        val now = Instant.now(clock)
        val clientPkg = clientPackageRepository.save(
            ClientPackage(
                client = client,
                packageDef = pkg,
                master = pkg.master,
                service = pkg.service,
                sessionsTotal = pkg.sessionsTotal,
                sessionsRemaining = pkg.sessionsTotal,
                priceKopecks = pkg.priceKopecks,
                expiresAt = now.plus(Duration.ofDays(pkg.validDays.toLong())),
            ),
        )
        // Manual issue grants value with no payment row — audit it (no PII, just the ids).
        auditService.log(
            "PACKAGE_ISSUED", masterUser.id, "MASTER", requireNotNull(clientPkg.id).toString(),
            """{"packageId":"$packageId","clientId":"$clientId","sessions":${pkg.sessionsTotal}}""",
        )
        return ClientPackageDto.from(clientPkg)
    }
}
