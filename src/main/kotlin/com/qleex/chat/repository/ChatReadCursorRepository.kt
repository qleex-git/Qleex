package com.qleex.chat.repository

import com.qleex.chat.entity.ChatReadCursor
import com.qleex.chat.entity.ChatReadCursorId
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface ChatReadCursorRepository : JpaRepository<ChatReadCursor, ChatReadCursorId> {
    fun findByThreadIdAndUserId(threadId: UUID, userId: UUID): ChatReadCursor?
    fun findAllByThreadIdInAndUserId(threadIds: List<UUID>, userId: UUID): List<ChatReadCursor>
}
