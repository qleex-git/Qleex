package com.qleex.chat.block

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** Pair-level chat blocking (client↔master). */
@Service
class ChatBlockService(
    private val repository: ChatBlockRepository,
    private val clock: Clock,
    private val meterRegistry: MeterRegistry,
) {
    /** True if either party blocked the other — gates all messaging in the pair. */
    @Transactional(readOnly = true)
    fun isBlockedBetween(a: UUID, b: UUID): Boolean = repository.existsBetween(a, b)

    @Transactional(readOnly = true)
    fun blockedPeerIds(userId: UUID): Set<UUID> = repository.blockedPeerIds(userId).toSet()

    @Transactional
    fun block(blocker: UUID, target: UUID) {
        if (blocker == target) return
        if (repository.findByBlockerIdAndTargetId(blocker, target) != null) return
        try {
            repository.save(ChatBlock(blockerId = blocker, targetId = target, createdAt = Instant.now(clock)))
            meterRegistry.counter("chat_block_total", "action", "block").increment()
        } catch (_: org.springframework.dao.DataIntegrityViolationException) {
            // Concurrent double-block — already present, nothing to do.
        }
    }

    @Transactional
    fun unblock(blocker: UUID, target: UUID) {
        repository.findByBlockerIdAndTargetId(blocker, target)?.let {
            repository.delete(it)
            meterRegistry.counter("chat_block_total", "action", "unblock").increment()
        }
    }
}
