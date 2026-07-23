package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.BlockedClientDto
import com.qleex.clientnotes.entity.ClientBlock
import com.qleex.common.TextNormalizer
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * «Чёрный список» — a master blocks a specific client from ONLINE self-booking (V88).
 * A blocked client can still be logged as a walk-in (that is the master's own action).
 * Enforcement lives in [com.qleex.bookings.BookingService.createBooking].
 */
@Service
class ClientBlockService(
    private val clientBlockRepository: ClientBlockRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val bookingRepository: BookingRepository,
    private val userRepository: UserRepository,
    private val auditService: AuditService,
    private val objectMapper: tools.jackson.databind.ObjectMapper,
) {
    @Transactional(readOnly = true)
    fun listBlocked(owner: User): List<BlockedClientDto> {
        val master = ownedMaster(owner)
        return clientBlockRepository.findAllByMasterIdOrderByCreatedAtDesc(master.id!!)
            .map { BlockedClientDto.from(it) }
    }

    @Transactional
    fun block(owner: User, clientId: UUID, reason: String?): BlockedClientDto {
        val master = ownedMaster(owner)
        val masterId = master.id!!
        // Only a real client of this master may be blocked — same ownership gate as tags/notes
        // (MasterTagService). Prevents blocking arbitrary user ids.
        if (!bookingRepository.existsByMasterIdAndClientId(masterId, clientId)) {
            throw BusinessRuleException("Этот клиент не найден среди ваших")
        }
        val normalizedReason = TextNormalizer.normalizeOrNull(reason, 500)
        // Idempotent: re-blocking updates the reason instead of tripping the unique constraint.
        val existing = clientBlockRepository.findByMasterIdAndClientId(masterId, clientId)
        val saved = if (existing != null) {
            existing.reason = normalizedReason
            existing.updatedAt = Instant.now()
            clientBlockRepository.save(existing)
        } else {
            clientBlockRepository.save(
                ClientBlock(
                    master = master,
                    // getReferenceById → a managed proxy for the FK, no extra SELECT; the
                    // existsBy check above already proved the client row is real.
                    client = userRepository.getReferenceById(clientId),
                    reason = normalizedReason,
                ),
            )
        }
        // A master barring a client from self-booking is an adversarial, third-party-affecting
        // action (dispute-prone) — audited like its sibling `referrals`. Reason goes to the
        // dedicated audit field; clientId/masterId to metadata (resolved to names at read time).
        auditService.log(
            action = "CLIENT_BLOCKED",
            actorId = owner.id,
            entityType = "CLIENT_BLOCK",
            entityId = saved.id?.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("clientId" to clientId, "masterId" to masterId)),
            reason = normalizedReason,
        )
        return BlockedClientDto.from(saved)
    }

    @Transactional
    fun unblock(owner: User, clientId: UUID) {
        val master = ownedMaster(owner)
        val masterId = master.id!!
        // deleteBy returns the row count → only audit a real unblock, not a no-op.
        if (clientBlockRepository.deleteByMasterIdAndClientId(masterId, clientId) > 0) {
            auditService.log(
                action = "CLIENT_UNBLOCKED",
                actorId = owner.id,
                entityType = "CLIENT_BLOCK",
                entityId = null,
                metadata = objectMapper.writeValueAsString(mapOf("clientId" to clientId, "masterId" to masterId)),
            )
        }
    }

    private fun ownedMaster(owner: User) =
        masterProfileRepository.findByUserId(requireNotNull(owner.id) { "owner not persisted" })
            ?: throw NotFoundException("Профиль мастера не найден")
}
