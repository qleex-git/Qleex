package com.qleex.payments.repository

import com.qleex.payments.entity.TrustedDevice
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.time.Instant
import java.util.UUID

interface TrustedDeviceRepository : JpaRepository<TrustedDevice, UUID> {

    fun findByUserIdAndDeviceId(userId: UUID, deviceId: String): TrustedDevice?

    fun findByUserId(userId: UUID): List<TrustedDevice>

    @Query("SELECT d FROM TrustedDevice d WHERE d.user.id = :userId AND d.trustStatus = 'TRUSTED'")
    fun findTrustedByUserId(userId: UUID): List<TrustedDevice>

    @Query(
        "SELECT d FROM TrustedDevice d WHERE d.trustStatus = 'TRUSTED' AND d.trustExpiresAt < :now"
    )
    fun findExpiredTrustedDevices(now: Instant): List<TrustedDevice>

    @Query("SELECT COUNT(d) FROM TrustedDevice d WHERE d.user.id = :userId AND d.trustStatus = 'TRUSTED'")
    fun countTrustedByUserId(userId: UUID): Int
}
