package com.qleex.chat.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Table
import java.io.Serializable
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "chat_read_cursors")
@IdClass(ChatReadCursorId::class)
class ChatReadCursor(
    @Id
    @Column(name = "thread_id")
    val threadId: UUID,

    @Id
    @Column(name = "user_id")
    val userId: UUID,

    @Column(name = "last_read_at", nullable = false)
    var lastReadAt: Instant,

    @Column(name = "updated_at", nullable = false)
    var updatedAt: Instant = Instant.now(),
)

data class ChatReadCursorId(
    val threadId: UUID? = null,
    val userId: UUID? = null,
) : Serializable
