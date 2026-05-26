package com.qleex.retention.repository

import com.qleex.retention.entity.NotificationCategoryOptOut
import com.qleex.retention.enums.SuppressionCategory
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface NotificationCategoryOptOutRepository : JpaRepository<NotificationCategoryOptOut, UUID> {

    fun existsByUserIdAndCategory(userId: UUID, category: SuppressionCategory): Boolean

    fun findByUserIdAndCategory(userId: UUID, category: SuppressionCategory): NotificationCategoryOptOut?

    fun deleteByUserIdAndCategory(userId: UUID, category: SuppressionCategory)

    // Stage 5 — read all opt-outs for one user (DataExport + service-level
    // categories Map projection).
    fun findAllByUserId(userId: UUID): List<NotificationCategoryOptOut>

    // Stage 5 — batch lookup for §11.5 campaign fan-out. Single SELECT for
    // 1000-recipient campaign instead of 1000 existsBy* calls.
    fun findAllByUserIdInAndCategory(
        userIds: Collection<UUID>,
        category: SuppressionCategory,
    ): List<NotificationCategoryOptOut>

    // Stage 5 — explicit purge on account deletion (152-ФЗ).
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM NotificationCategoryOptOut o WHERE o.user.id = :userId")
    fun deleteAllByUserId(@Param("userId") userId: UUID): Int
}
