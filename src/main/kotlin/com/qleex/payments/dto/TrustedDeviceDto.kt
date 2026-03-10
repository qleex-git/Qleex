package com.qleex.payments.dto

import com.qleex.payments.entity.TrustedDevice
import java.time.Instant
import java.util.UUID

data class TrustedDeviceDto(
    val id: UUID,
    val deviceId: String,
    val platform: String,
    val deviceName: String?,
    val trustStatus: String,
    val trustedAt: Instant?,
    val trustExpiresAt: Instant?,
    val lastSeenAt: Instant,
    val createdAt: Instant,
) {
    companion object {
        fun from(entity: TrustedDevice) = TrustedDeviceDto(
            id = entity.id!!,
            deviceId = entity.deviceId,
            platform = entity.platform.name,
            deviceName = entity.deviceName,
            trustStatus = entity.trustStatus.name,
            trustedAt = entity.trustedAt,
            trustExpiresAt = entity.trustExpiresAt,
            lastSeenAt = entity.lastSeenAt,
            createdAt = entity.createdAt,
        )
    }
}
