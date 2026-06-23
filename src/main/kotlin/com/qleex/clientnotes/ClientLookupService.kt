package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.IdentifierMasker
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.ClientLookupDto
import com.qleex.clientnotes.dto.ClientReliabilityDto
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ResponseStatus

/** 429 when a master probes the dup-lookup too fast. */
@ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
class LookupRateLimitedException(message: String) : RuntimeException(message)

/**
 * Walk-in phone dup-detection. Strictly scoped: returns a client ONLY when the normalised phone
 * already belongs to one of THIS master's clients (≥1 booking together). A stranger's number — or
 * a registered user who has never booked with this master — returns null, so the endpoint can't be
 * used as a global phone→identity oracle. Rate-limited + audited.
 *
 * Also hosts [getClientReliability] — the by-clientId no-show reliability read for the CRM client
 * card (feature #1) — because the deposit-risk service + the same own-client scoping gate live here.
 */
@Service
class ClientLookupService(
    private val masterProfileRepository: MasterProfileRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val bookingRepository: BookingRepository,
    private val auditService: AuditService,
    private val rateLimiter: ClientLookupRateLimiter,
    // Trailing-default — feature #1 «Депозит по риску» booking-time reliability signal (null when the
    // service is absent in older test constructions or the feature flag is off → no signal surfaced).
    private val depositRiskService: com.qleex.deposit.DepositRiskService? = null,
) {

    @Transactional(readOnly = true)
    fun lookupByPhone(masterUser: com.qleex.users.entity.User, rawPhone: String): ClientLookupDto? {
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id))
            ?: throw NotFoundException("Профиль мастера не найден")
        val masterId = requireNotNull(master.id)

        if (!rateLimiter.tryAcquire(masterId)) {
            throw LookupRateLimitedException("Слишком много запросов — подождите минуту")
        }

        // Invalid number → 400 (the FE validates too); never reveals anything.
        val normalized = PhoneNormalizer.normalize(rawPhone)

        val identity = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, normalized, AccountContext.CLIENT)
        val clientUser = identity?.user
        // Scoping gate: only own clients. Mismatch or non-client → null, audited as a miss.
        if (clientUser?.id == null || !bookingRepository.existsByMasterIdAndClientId(masterId, clientUser.id!!)) {
            audit(masterUser.id, masterId, matched = false)
            return null
        }
        val clientId = clientUser.id!!

        val lastVisit = bookingRepository.findFirstByMasterIdAndClientIdOrderByStartsAtDesc(masterId, clientId)
        val lastCompleted = bookingRepository
            .findFirstByMasterIdAndClientIdAndStatusOrderByStartsAtDesc(masterId, clientId, BookingStatus.COMPLETED)
        val completedVisits = bookingRepository
            .countByClientIdAndMasterIdAndStatus(clientId, masterId, BookingStatus.COMPLETED)

        // feature #1 — booking-time reliability signal (null when the deposit-risk feature is off).
        // Same scoping as the rest of the DTO: only ever computed for an existing client of this master.
        val risk = depositRiskService?.evaluate(clientId, masterId)

        audit(masterUser.id, masterId, matched = true)
        return ClientLookupDto(
            clientId = clientId,
            name = clientUser.name,
            maskedPhone = IdentifierMasker.mask(normalized),
            lastVisitAt = lastVisit?.startsAt,
            completedVisits = completedVisits,
            lastServiceId = lastCompleted?.service?.id,
            reliabilityRisk = risk?.riskLevel,
            noShowCount = risk?.noShowCount,
            lateCancelCount = risk?.lateCancelCount,
            recommendedDepositPercent = risk?.recommendedDepositPercent,
        )
    }

    /**
     * Feature #1 «Депозит по риску» — the no-show reliability signal for a single client, for the CRM
     * card. Returns null when (a) the client is NOT one of this master's own (scoping gate — the
     * no-show/late-cancel counts are platform-wide, so an arbitrary clientId must not leak them), or
     * (b) the deposit-risk feature is off (`app.deposit.risk.enabled` → evaluate returns null). No
     * rate-limit needed: unlike the phone lookup this is not an enumeration oracle (the clientId comes
     * from the master's own list and the scoping gate confirms the relationship).
     */
    @Transactional(readOnly = true)
    fun getClientReliability(masterUser: com.qleex.users.entity.User, clientId: java.util.UUID): ClientReliabilityDto? {
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id))
            ?: throw NotFoundException("Профиль мастера не найден")
        val masterId = requireNotNull(master.id)

        if (!bookingRepository.existsByMasterIdAndClientId(masterId, clientId)) return null

        val risk = depositRiskService?.evaluate(clientId, masterId) ?: return null
        return ClientReliabilityDto(
            reliabilityRisk = risk.riskLevel,
            noShowCount = risk.noShowCount,
            lateCancelCount = risk.lateCancelCount,
            recommendedDepositPercent = risk.recommendedDepositPercent,
        )
    }

    private fun audit(actorId: java.util.UUID?, masterId: java.util.UUID, matched: Boolean) {
        // Never log the raw/normalised phone — only whether it matched an existing client.
        auditService.log("CLIENT_PHONE_LOOKUP", actorId, "MASTER", masterId.toString(),
            """{"matched":$matched}""")
    }
}
