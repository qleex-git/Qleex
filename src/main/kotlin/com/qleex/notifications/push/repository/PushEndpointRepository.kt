package com.qleex.notifications.push.repository

import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.EndpointStatus
import com.qleex.notifications.push.enums.PushPlatform
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface PushEndpointRepository : JpaRepository<PushEndpoint, UUID> {
    fun findByUserIdAndPlatformAndEndpoint(userId: UUID, platform: PushPlatform, endpoint: String): PushEndpoint?

    fun findAllByUserIdAndStatus(userId: UUID, status: EndpointStatus): List<PushEndpoint>

    fun findAllByUserId(userId: UUID): List<PushEndpoint>

    fun countByUserId(userId: UUID): Int

    @Query(
        """
        SELECT e FROM PushEndpoint e
        WHERE e.status = 'ACTIVE'
          AND (e.lastSeenAt IS NOT NULL AND e.lastSeenAt < :cutoff
               OR e.failureCount >= :maxFailures)
        """
    )
    fun findStaleEndpoints(cutoff: Instant, maxFailures: Int): List<PushEndpoint>

    fun existsByUserIdAndStatus(userId: UUID, status: EndpointStatus): Boolean
}
