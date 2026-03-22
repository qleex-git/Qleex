package com.qleex.giftcards.repository

import com.qleex.giftcards.entity.GiftCardUsage
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface GiftCardUsageRepository : JpaRepository<GiftCardUsage, UUID> {
    fun findByGiftCardIdAndBookingId(giftCardId: UUID, bookingId: UUID): GiftCardUsage?
}
