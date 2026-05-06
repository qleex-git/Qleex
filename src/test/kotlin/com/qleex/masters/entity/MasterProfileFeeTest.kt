package com.qleex.masters.entity

import com.qleex.fixtures.MasterTestFixtures
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

class MasterProfileFeeTest {

    private val ref = Instant.parse("2026-05-06T12:00:00Z")

    private fun master(
        platformFeePercent: BigDecimal = BigDecimal("5.00"),
        feePromotionEndsAt: Instant? = null,
    ): MasterProfile = MasterTestFixtures.masterProfile(
        user = testUser(id = UUID.randomUUID(), role = Role.MASTER),
        displayName = "Test",
    ).apply {
        this.platformFeePercent = platformFeePercent
        this.feePromotionEndsAt = feePromotionEndsAt
    }

    @Test
    fun `effective fee is zero while promo deadline is in the future`() {
        val m = master(feePromotionEndsAt = ref.plusSeconds(3600))
        assertEquals(BigDecimal.ZERO, m.effectivePlatformFeePercent(ref))
    }

    @Test
    fun `effective fee falls back to platformFeePercent once promo expires`() {
        val m = master(feePromotionEndsAt = ref.minusSeconds(1))
        assertEquals(BigDecimal("5.00"), m.effectivePlatformFeePercent(ref))
    }

    @Test
    fun `effective fee falls back when promo is null (Founding lifetime or never granted)`() {
        val m = master(platformFeePercent = BigDecimal.ZERO, feePromotionEndsAt = null)
        assertEquals(BigDecimal.ZERO, m.effectivePlatformFeePercent(ref))

        val regular = master(platformFeePercent = BigDecimal("5.00"), feePromotionEndsAt = null)
        assertEquals(BigDecimal("5.00"), regular.effectivePlatformFeePercent(ref))
    }

    @Test
    fun `boundary at exact deadline returns the post-promo rate`() {
        // isAfter is strict: deadline == now ⇒ promo no longer active.
        val m = master(feePromotionEndsAt = ref)
        assertEquals(BigDecimal("5.00"), m.effectivePlatformFeePercent(ref))
    }
}
