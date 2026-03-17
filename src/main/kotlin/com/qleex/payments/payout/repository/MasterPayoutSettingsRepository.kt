package com.qleex.payments.payout.repository

import com.qleex.payments.entity.MasterPayoutSettings
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface MasterPayoutSettingsRepository : JpaRepository<MasterPayoutSettings, UUID> {

    fun findByMasterId(masterId: UUID): MasterPayoutSettings?
}
