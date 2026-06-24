package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.auth.dto.ClaimableStubDto
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.ContactKind
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper

/**
 * T2.4 — registration-time claim of a master-created off-platform record ("Вы [имя]?").
 *
 * The client-initiated counterpart of the master-initiated [ClientMergeService.merge]. Where the
 * master path is authorized by stub ownership, this path is authorized by **proven phone possession**:
 * the survivor just verified the same number via OTP, so every live STUB that recorded that E.164 is,
 * by construction, this person's own footprint and may be folded into their fresh account.
 *
 * Two operations:
 *  - [findClaimablePreview] — read-only, drives the verify-response banner (name + booking count).
 *  - [claimByPhone] — destructive, runs inside the `/auth/registration/complete` transaction so the
 *    repoint commits atomically with account creation. Reuses [ClientMergeService.repointAndTombstone]
 *    (the same collision-resolution + 12-table repoint + tombstone the master merge uses).
 *
 * Gated by [StubClaimProperties]; callers only reach here when the flag is on.
 */
@Service
class StubClaimService(
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val bookingRepository: BookingRepository,
    private val clientMergeService: ClientMergeService,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Privacy-minimised preview for the "Вы [имя]?" plate. Returns the first non-blank name a master
     * recorded for this number + how many non-cancelled bookings would transfer, or null when nothing
     * is claimable. [normalizedPhone] is the RU-E.164 the caller already verified via OTP.
     */
    // REQUIRES_NEW: the preview is non-essential decoration on the verify response. Run it in its own
    // tx so that if the SELECT/COUNT ever errors, only this throwaway tx aborts — the caller (AuthService)
    // swallows it and the OTP-verify tx (which already issued the pending token + audit) commits intact.
    // A read-only failure must never cost the user their in-progress signup.
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    fun findClaimablePreview(normalizedPhone: String): ClaimableStubDto? {
        val stubs = userRepository
            .findByStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(normalizedPhone, ContactKind.STUB)
        if (stubs.isEmpty()) return null
        val ids = stubs.mapNotNull { it.id }
        if (ids.isEmpty()) return null
        val bookingCount = bookingRepository
            .countByClientIdInAndStatusNot(ids, BookingStatus.CANCELLED)
            .toInt()
        val name = stubs.firstNotNullOfOrNull { it.name?.takeIf { n -> n.isNotBlank() } }
        return ClaimableStubDto(name = name, bookingCount = bookingCount)
    }

    /**
     * Fold every live STUB recorded for [normalizedPhone] into [survivor]. Returns the number of stubs
     * merged (0 when none / not owned). Authorization is **phone possession**: defence-in-depth, the
     * survivor must hold a verified PHONE identity for exactly this number (always true on the real
     * post-OTP path; a mismatch fails closed — never claim someone else's footprint).
     *
     * MUST run inside the account-creation transaction (the repoint commits atomically with the new
     * user). Each stub is pessimistically locked so a concurrent master-merge of the same stub
     * serialises on the already-tombstoned guard.
     */
    @Transactional
    fun claimByPhone(survivor: User, normalizedPhone: String): Int {
        val survivorId = requireNotNull(survivor.id) { "survivor must be persisted before claim" }

        val ownsPhone = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, normalizedPhone, survivor.accountContext)
            ?.let { it.verified && it.user.id == survivorId } ?: false
        if (!ownsPhone) {
            // Should never happen on the real flow (survivor was just created with this identity).
            // Fail closed: audit + skip rather than risk merging a third party's bookings.
            log.warn("Stub-claim rejected: survivor {} does not own the supplied phone identity", survivorId)
            auditService.log(
                action = "STUB_CLAIM_REJECTED", actorId = survivorId, entityType = "USER",
                metadata = objectMapper.writeValueAsString(mapOf("reason" to "phone_not_owned")),
            )
            meterRegistry.counter("clients.stub_claim", "result", "rejected").increment()
            return 0
        }

        // Snapshot the candidate set, then lock+merge each. A phone-stub created by a concurrent
        // walk-in AFTER this read won't be in the set — an accepted, benign gap: the missed stub stays
        // live and is claimable later (master merge, or a future claim), never corrupted. Closing it
        // would need a re-query loop; not worth the added complexity on this tx-critical path.
        val candidates = userRepository
            .findByStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(normalizedPhone, ContactKind.STUB)
        val mergedStubIds = mutableListOf<String>()
        var rowsRepointed = 0
        for (candidate in candidates) {
            val candidateId = candidate.id ?: continue
            if (candidateId == survivorId) continue
            // Lock the stub so a concurrent master merge/claim of the same row serialises here and the
            // loser sees the tombstone below (idempotent — no double repoint).
            val stub = userRepository.findByIdForUpdate(candidateId) ?: continue
            if (stub.contactKind != ContactKind.STUB || stub.mergedIntoUserId != null) continue
            rowsRepointed += clientMergeService.repointAndTombstone(stub, survivor)
            mergedStubIds += candidateId.toString()
        }

        if (mergedStubIds.isNotEmpty()) {
            auditService.log(
                action = "STUB_CLAIMED_AT_REGISTRATION", actorId = survivorId,
                entityType = "USER", entityId = survivorId.toString(),
                metadata = objectMapper.writeValueAsString(
                    mapOf("stubsMerged" to mergedStubIds.size, "rowsRepointed" to rowsRepointed, "stubIds" to mergedStubIds),
                ),
            )
            meterRegistry.counter("clients.stub_claim", "result", "claimed").increment()
        }
        return mergedStubIds.size
    }
}
