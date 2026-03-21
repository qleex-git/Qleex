package com.qleex.notifications.push.repository

import com.qleex.notifications.push.entity.PushDeliveryAttempt
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface PushDeliveryAttemptRepository : JpaRepository<PushDeliveryAttempt, UUID> {
    fun findAllByDeliveryId(deliveryId: UUID): List<PushDeliveryAttempt>
}
