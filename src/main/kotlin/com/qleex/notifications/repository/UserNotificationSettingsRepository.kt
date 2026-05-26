package com.qleex.notifications.repository

import com.qleex.notifications.entity.UserNotificationSettings
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface UserNotificationSettingsRepository : JpaRepository<UserNotificationSettings, UUID> {

    fun findByUserId(userId: UUID): UserNotificationSettings?

    fun findAllByUserIdIn(userIds: Collection<UUID>): List<UserNotificationSettings>

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM UserNotificationSettings s WHERE s.userId = :userId")
    fun deleteAllByUserId(@Param("userId") userId: UUID): Int
}
