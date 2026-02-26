package com.qlee.subscriptions

import com.qlee.common.exception.BusinessRuleException
import com.qlee.common.exception.NotFoundException
import com.qlee.masters.entity.MasterProfile
import com.qlee.subscriptions.dto.SubscriptionDto
import com.qlee.subscriptions.entity.Subscription
import com.qlee.subscriptions.enums.SubscriptionPlan
import com.qlee.subscriptions.enums.SubscriptionStatus
import com.qlee.subscriptions.repository.SubscriptionRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class SubscriptionService(
    private val subscriptionRepository: SubscriptionRepository,
) {

    fun getActiveSubscription(masterId: UUID): Subscription? =
        subscriptionRepository.findByMasterIdAndStatus(masterId, SubscriptionStatus.ACTIVE)

    fun isPremiumMaster(masterId: UUID): Boolean {
        val sub = getActiveSubscription(masterId) ?: return false
        return sub.plan == SubscriptionPlan.PREMIUM && (sub.endsAt == null || sub.endsAt!!.isAfter(Instant.now()))
    }

    @Transactional
    fun subscribe(master: MasterProfile, plan: SubscriptionPlan): SubscriptionDto {
        if (plan == SubscriptionPlan.FREE) {
            throw BusinessRuleException("Cannot subscribe to FREE plan")
        }

        val existing = getActiveSubscription(master.id!!)
        if (existing != null && existing.plan == SubscriptionPlan.PREMIUM) {
            throw BusinessRuleException("Already subscribed to PREMIUM")
        }

        // Cancel any existing active subscription
        existing?.let {
            it.status = SubscriptionStatus.CANCELLED
            subscriptionRepository.save(it)
        }

        val subscription = subscriptionRepository.save(
            Subscription(
                master = master,
                plan = plan,
                endsAt = Instant.now().plus(30, ChronoUnit.DAYS),
            )
        )
        return SubscriptionDto.from(subscription)
    }

    @Transactional
    fun cancel(masterId: UUID): SubscriptionDto {
        val subscription = getActiveSubscription(masterId)
            ?: throw NotFoundException("No active subscription found")

        subscription.status = SubscriptionStatus.CANCELLED
        subscriptionRepository.save(subscription)
        return SubscriptionDto.from(subscription)
    }
}
