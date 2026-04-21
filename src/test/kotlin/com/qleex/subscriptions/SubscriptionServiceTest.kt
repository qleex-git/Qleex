package com.qleex.subscriptions

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.subscriptions.entity.Subscription
import com.qleex.subscriptions.enums.SubscriptionPlan
import com.qleex.subscriptions.enums.SubscriptionStatus
import com.qleex.subscriptions.repository.SubscriptionRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.*

@ExtendWith(MockitoExtension::class)
class SubscriptionServiceTest {

    @Mock lateinit var subscriptionRepository: SubscriptionRepository

    private lateinit var subscriptionService: SubscriptionService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val subId = UUID.fromString("00000000-0000-0000-0000-000000000070")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    private val clock = Clock.fixed(Instant.parse("2026-04-21T12:00:00Z"), ZoneOffset.UTC)

    @BeforeEach
    fun setUp() {
        subscriptionService = SubscriptionService(subscriptionRepository, clock)
    }

    @Test
    fun `subscribe creates ACTIVE PREMIUM subscription`() {
        val master = testMasterProfile()
        whenever(subscriptionRepository.findByMasterIdAndStatus(masterId, SubscriptionStatus.ACTIVE))
            .thenReturn(null)
        whenever(subscriptionRepository.save(any<Subscription>())).thenAnswer {
            val s = it.arguments[0] as Subscription
            setId(s, subId)
            s
        }

        val result = subscriptionService.subscribe(master, SubscriptionPlan.PREMIUM)

        assertEquals(subId, result.id)
        assertEquals(SubscriptionPlan.PREMIUM, result.plan)
        assertEquals(SubscriptionStatus.ACTIVE, result.status)
        assertNotNull(result.endsAt)
    }

    @Test
    fun `subscribe throws when already PREMIUM`() {
        val master = testMasterProfile()
        val existing = Subscription(
            master = master, plan = SubscriptionPlan.PREMIUM,
            endsAt = Instant.now().plus(10, ChronoUnit.DAYS),
        ).also { setId(it, subId) }

        whenever(subscriptionRepository.findByMasterIdAndStatus(masterId, SubscriptionStatus.ACTIVE))
            .thenReturn(existing)

        assertThrows(BusinessRuleException::class.java) {
            subscriptionService.subscribe(master, SubscriptionPlan.PREMIUM)
        }
    }

    @Test
    fun `cancel changes status to CANCELLED`() {
        val master = testMasterProfile()
        val sub = Subscription(
            master = master, plan = SubscriptionPlan.PREMIUM,
            endsAt = Instant.now().plus(10, ChronoUnit.DAYS),
        ).also { setId(it, subId) }

        whenever(subscriptionRepository.findByMasterIdAndStatus(masterId, SubscriptionStatus.ACTIVE))
            .thenReturn(sub)
        whenever(subscriptionRepository.save(any<Subscription>())).thenAnswer { it.arguments[0] }

        val result = subscriptionService.cancel(masterId)

        assertEquals(SubscriptionStatus.CANCELLED, result.status)
    }

    @Test
    fun `cancel throws when no active subscription`() {
        whenever(subscriptionRepository.findByMasterIdAndStatus(masterId, SubscriptionStatus.ACTIVE))
            .thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            subscriptionService.cancel(masterId)
        }
    }

    @Test
    fun `isPremiumMaster returns true for active PREMIUM`() {
        val master = testMasterProfile()
        val sub = Subscription(
            master = master, plan = SubscriptionPlan.PREMIUM,
            endsAt = Instant.now().plus(10, ChronoUnit.DAYS),
        ).also { setId(it, subId) }

        whenever(subscriptionRepository.findByMasterIdAndStatus(masterId, SubscriptionStatus.ACTIVE))
            .thenReturn(sub)

        assertTrue(subscriptionService.isPremiumMaster(masterId))
    }

    @Test
    fun `isPremiumMaster returns false when no subscription`() {
        whenever(subscriptionRepository.findByMasterIdAndStatus(masterId, SubscriptionStatus.ACTIVE))
            .thenReturn(null)

        assertFalse(subscriptionService.isPremiumMaster(masterId))
    }

    @Test
    fun `isPremiumMaster returns false when subscription expired`() {
        val master = testMasterProfile()
        val sub = Subscription(
            master = master, plan = SubscriptionPlan.PREMIUM,
            endsAt = Instant.now().minus(1, ChronoUnit.DAYS),
        ).also { setId(it, subId) }

        whenever(subscriptionRepository.findByMasterIdAndStatus(masterId, SubscriptionStatus.ACTIVE))
            .thenReturn(sub)

        assertFalse(subscriptionService.isPremiumMaster(masterId))
    }
}
