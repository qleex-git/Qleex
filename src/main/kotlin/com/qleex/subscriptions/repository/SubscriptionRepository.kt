package com.qleex.subscriptions.repository

import com.qleex.subscriptions.entity.Subscription
import com.qleex.subscriptions.enums.SubscriptionStatus
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SubscriptionRepository : JpaRepository<Subscription, UUID> {
    fun findByMasterIdAndStatus(masterId: UUID, status: SubscriptionStatus): Subscription?
}
