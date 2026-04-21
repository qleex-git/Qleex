package com.qleex.subscriptions

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.subscriptions.dto.SubscriptionDto
import com.qleex.subscriptions.entity.Subscription
import com.qleex.subscriptions.enums.SubscriptionPlan
import com.qleex.subscriptions.enums.SubscriptionStatus
import com.qleex.subscriptions.repository.SubscriptionRepository
import org.springframework.cache.annotation.CacheEvict
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class SubscriptionService(
    private val subscriptionRepository: SubscriptionRepository,
    private val clock: Clock,
) {

    fun getActiveSubscription(masterId: UUID): Subscription? =
        subscriptionRepository.findByMasterIdAndStatus(masterId, SubscriptionStatus.ACTIVE)

    fun isPremiumMaster(masterId: UUID): Boolean {
        val sub = getActiveSubscription(masterId) ?: return false
        return sub.plan == SubscriptionPlan.PREMIUM && (sub.endsAt == null || sub.endsAt!!.isAfter(Instant.now(clock)))
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun subscribe(master: MasterProfile, plan: SubscriptionPlan): SubscriptionDto {
        if (plan == SubscriptionPlan.FREE) {
            throw BusinessRuleException("Невозможно подписаться на бесплатный план")
        }

        val existing = getActiveSubscription(master.id!!)
        if (existing != null && existing.plan == SubscriptionPlan.PREMIUM) {
            throw BusinessRuleException("Вы уже подписаны на PREMIUM")
        }

        // Cancel any existing active subscription
        existing?.let {
            it.status = SubscriptionStatus.CANCELLED
            subscriptionRepository.save(it)
        }

        // Fixed 30-day billing cycle from server UTC time. Hardcoded for MVP single-tier pricing.
        // Will be configurable per plan when pricing tiers are introduced.
        val subscription = subscriptionRepository.save(
            Subscription(
                master = master,
                plan = plan,
                endsAt = Instant.now(clock).plus(30, ChronoUnit.DAYS),
            )
        )
        return SubscriptionDto.from(subscription)
    }

    @Transactional
    @CacheEvict(value = ["masters-list", "master-profile"], allEntries = true)
    fun cancel(masterId: UUID): SubscriptionDto {
        val subscription = getActiveSubscription(masterId)
            ?: throw NotFoundException("Активная подписка не найдена")

        subscription.status = SubscriptionStatus.CANCELLED
        subscriptionRepository.save(subscription)
        return SubscriptionDto.from(subscription)
    }
}
