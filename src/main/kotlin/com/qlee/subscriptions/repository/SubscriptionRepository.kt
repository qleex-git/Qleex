package com.qlee.subscriptions.repository

import com.qlee.subscriptions.entity.Subscription
import com.qlee.subscriptions.enums.SubscriptionStatus
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SubscriptionRepository : JpaRepository<Subscription, UUID> {
    fun findByMasterIdAndStatus(masterId: UUID, status: SubscriptionStatus): Subscription?
}
