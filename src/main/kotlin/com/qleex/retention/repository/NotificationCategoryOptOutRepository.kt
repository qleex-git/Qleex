package com.qleex.retention.repository

import com.qleex.retention.entity.NotificationCategoryOptOut
import com.qleex.retention.enums.SuppressionCategory
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface NotificationCategoryOptOutRepository : JpaRepository<NotificationCategoryOptOut, UUID> {

    fun existsByUserIdAndCategory(userId: UUID, category: SuppressionCategory): Boolean

    fun findByUserIdAndCategory(userId: UUID, category: SuppressionCategory): NotificationCategoryOptOut?

    fun deleteByUserIdAndCategory(userId: UUID, category: SuppressionCategory)
}
