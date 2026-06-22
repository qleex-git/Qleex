package com.qleex.inventory.repository

import com.qleex.inventory.entity.MaterialConsumption
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface MaterialConsumptionRepository : JpaRepository<MaterialConsumption, UUID> {

    /** Idempotency guard — has this booking already been deducted (replay-safe)? */
    fun existsByBookingId(bookingId: UUID): Boolean
}
