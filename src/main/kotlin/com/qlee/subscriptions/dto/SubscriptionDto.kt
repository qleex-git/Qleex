package com.qlee.subscriptions.dto

import com.qlee.subscriptions.entity.Subscription
import com.qlee.subscriptions.enums.SubscriptionPlan
import com.qlee.subscriptions.enums.SubscriptionStatus
import java.time.Instant
import java.util.UUID

data class SubscriptionDto(
    val id: UUID,
    val plan: SubscriptionPlan,
    val status: SubscriptionStatus,
    val startsAt: Instant,
    val endsAt: Instant?,
) {
    companion object {
        fun from(s: Subscription) = SubscriptionDto(
            id = s.id!!,
            plan = s.plan,
            status = s.status,
            startsAt = s.startsAt,
            endsAt = s.endsAt,
        )
    }
}
