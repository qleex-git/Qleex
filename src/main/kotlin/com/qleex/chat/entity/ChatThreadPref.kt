package com.qleex.chat.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import java.io.Serializable
import java.time.Instant
import java.util.UUID

/** Per-user, per-thread inbox preferences (mute / pin / archive). Absent row = all-off. */
@Entity
@Table(name = "chat_thread_prefs")
@IdClass(ChatThreadPrefId::class)
class ChatThreadPref(
    @Id @Column(name = "thread_id") val threadId: UUID,
    @Id @Column(name = "user_id") val userId: UUID,
    @Column(nullable = false) var muted: Boolean = false,
    @Column(name = "pinned_at") var pinnedAt: Instant? = null,
    @Column(name = "archived_at") var archivedAt: Instant? = null,
    @Column(name = "updated_at", nullable = false) var updatedAt: Instant = Instant.now(),
)

data class ChatThreadPrefId(val threadId: UUID? = null, val userId: UUID? = null) : Serializable

interface ChatThreadPrefRepository : JpaRepository<ChatThreadPref, ChatThreadPrefId> {
    fun findByThreadIdAndUserId(threadId: UUID, userId: UUID): ChatThreadPref?
    fun findAllByUserId(userId: UUID): List<ChatThreadPref>
}
