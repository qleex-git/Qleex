package com.qleex.chat.block

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.io.Serializable
import java.time.Instant
import java.util.UUID

/** Pair-level chat block: [blockerId] won't receive/send chat from [targetId]. */
@Entity
@Table(name = "chat_blocks")
@IdClass(ChatBlockId::class)
class ChatBlock(
    @Id @Column(name = "blocker_id") val blockerId: UUID,
    @Id @Column(name = "target_id") val targetId: UUID,
    @Column(name = "created_at", nullable = false) val createdAt: Instant = Instant.now(),
)

data class ChatBlockId(val blockerId: UUID? = null, val targetId: UUID? = null) : Serializable

interface ChatBlockRepository : JpaRepository<ChatBlock, ChatBlockId> {
    fun findByBlockerIdAndTargetId(blockerId: UUID, targetId: UUID): ChatBlock?

    /** True if EITHER party blocked the other — used to gate all messaging in the pair. */
    @Query(
        """SELECT CASE WHEN COUNT(b) > 0 THEN true ELSE false END FROM ChatBlock b
           WHERE (b.blockerId = :a AND b.targetId = :b) OR (b.blockerId = :b AND b.targetId = :a)""",
    )
    fun existsBetween(@Param("a") a: UUID, @Param("b") b: UUID): Boolean

    /** All userIds the given user has blocked OR been blocked by — for inbox flags. */
    @Query(
        """SELECT CASE WHEN b.blockerId = :userId THEN b.targetId ELSE b.blockerId END
           FROM ChatBlock b WHERE b.blockerId = :userId OR b.targetId = :userId""",
    )
    fun blockedPeerIds(@Param("userId") userId: UUID): List<UUID>
}
