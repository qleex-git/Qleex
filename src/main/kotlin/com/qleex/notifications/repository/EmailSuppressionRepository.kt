package com.qleex.notifications.repository

import com.qleex.notifications.entity.EmailSuppression
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface EmailSuppressionRepository : JpaRepository<EmailSuppression, String> {
    /**
     * Pre-send check. The query hits the PK index directly — sub-millisecond
     * regardless of suppression-table size. Returning Boolean (rather than
     * Optional<EmailSuppression>) keeps callers from accidentally leaking the
     * full row through a log line or response payload.
     */
    fun existsByEmail(email: String): Boolean
}
