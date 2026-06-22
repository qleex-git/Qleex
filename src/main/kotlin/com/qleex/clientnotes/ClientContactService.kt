package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.auth.sender.PhoneNormalizer
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.ContactKind
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.util.UUID

/**
 * T1.1 — promotion bridge. Adds a phone to a master-created STUB client:
 *  - phone free → create a `UserAuthIdentity(PHONE)` (master-asserted, unverified) + flip the stub
 *    to REGISTERED + clear `stub_phone_e164`. A later real phone-OTP login matches that identity and
 *    reuses the (now real) account, inheriting the bookings the master logged.
 *  - phone already owned by another user → DO NOT silently fork a duplicate: reject with
 *    [ErrorCode.CLIENT_PHONE_TAKEN] + the conflicting `existingClientId` so the master can choose to
 *    explicitly MERGE (see ClientMergeService). Merge is destructive, so it is never automatic.
 *
 * Ownership: only the STUB's creating master may promote it.
 */
@Service
class ClientContactService(
    private val userRepository: UserRepository,
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
) {

    @Transactional
    fun addPhone(masterUser: User, clientId: UUID, rawPhone: String): User {
        val master = masterProfileRepository.findByUserId(requireNotNull(masterUser.id) { "master not persisted" })
            ?: throw NotFoundException("Профиль мастера не найден")
        val masterId = requireNotNull(master.id)

        val stub = userRepository.findById(clientId).orElseThrow { NotFoundException("Клиент не найден") }
        // Ownership + kind gate: only THIS master's own STUB can be promoted (404 — don't leak that
        // the id exists but isn't theirs). A REGISTERED client already has an account → nothing to do.
        if (stub.contactKind != ContactKind.STUB || stub.createdByMasterId != masterId || stub.mergedIntoUserId != null) {
            throw NotFoundException("Клиент не найден")
        }

        val normalized = PhoneNormalizer.normalize(rawPhone) // throws OTP_INVALID_IDENTIFIER on a bad number

        val existing = userAuthIdentityRepository
            .findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, normalized, AccountContext.CLIENT)
        if (existing != null) {
            throw phoneTakenException(masterId, existing.user)
        }

        try {
            userAuthIdentityRepository.save(
                UserAuthIdentity(
                    user = stub,
                    provider = AuthProvider.PHONE,
                    providerUserId = normalized,
                    verified = false, // master-asserted; a real phone-OTP login verifies it later.
                    accountContext = AccountContext.CLIENT,
                ),
            )
        } catch (ex: DataIntegrityViolationException) {
            // A concurrent promotion raced us to the UNIQUE(provider, provider_user_id, account_context).
            // Re-surface as the documented 409 (not a 500), mirroring the synchronous collision path.
            val owner = userAuthIdentityRepository
                .findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, normalized, AccountContext.CLIENT)
                ?.user
            throw owner?.let { phoneTakenException(masterId, it) }
                ?: BusinessRuleException("Этот телефон уже принадлежит другому клиенту", ErrorCode.CLIENT_PHONE_TAKEN)
        }
        stub.contactKind = ContactKind.REGISTERED
        stub.stubPhoneE164 = null
        userRepository.save(stub)

        auditService.log(
            "CLIENT_STUB_PROMOTED", masterUser.id, "USER", clientId.toString(),
            objectMapper.writeValueAsString(mapOf("masterId" to masterId.toString())),
        )
        return stub
    }

    /**
     * Build the 409 for a phone already owned by another account. Disclose `existingClientId` ONLY
     * when that account is already THIS master's client (a booking with them OR a stub they created)
     * — then a merge is possible and the FE offers it. For a stranger's account, withhold the id and
     * the "объедините" hint: the master can't merge with someone they've never served, and leaking
     * the id would turn this endpoint into a phone→Qleex-user enumeration oracle (152-ФЗ minimisation).
     */
    private fun phoneTakenException(masterId: UUID, owner: User): BusinessRuleException {
        val ownerId = requireNotNull(owner.id)
        val isMyClient = owner.createdByMasterId == masterId ||
            bookingRepository.existsByMasterIdAndClientId(masterId, ownerId)
        return BusinessRuleException(
            "Этот телефон уже принадлежит другому клиенту" + if (isMyClient) " — объедините клиентов" else "",
            ErrorCode.CLIENT_PHONE_TAKEN,
            if (isMyClient) mapOf("existingClientId" to ownerId.toString()) else null,
        )
    }
}
