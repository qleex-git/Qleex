package com.qleex.admin.dto

import com.qleex.masters.entity.MasterProfile
import java.time.Instant
import java.util.UUID

/**
 * One row in the admin address-verification queue. Mirrors [AdminPortfolioPhotoDto]
 * (master content needing review). Carries enough to render a map preview and act.
 */
data class AdminMasterAddressDto(
    val masterId: UUID,
    val masterDisplayName: String,
    val city: String?,
    val address: String?,
    val shortAddress: String?,
    val latitude: Double?,
    val longitude: Double?,
    val geoSource: String?,
    val precisionLevel: String,
    val addressVerification: String,
    val landmark: String?,
    val updatedAt: Instant,
) {
    companion object {
        fun from(p: MasterProfile) = AdminMasterAddressDto(
            masterId = p.id!!,
            masterDisplayName = p.displayName,
            city = p.city,
            address = p.address,
            shortAddress = p.shortAddress,
            latitude = p.latitude,
            longitude = p.longitude,
            geoSource = p.geoSource?.name,
            precisionLevel = p.precisionLevel.name,
            addressVerification = p.addressVerification.name,
            landmark = p.landmark,
            updatedAt = p.updatedAt,
        )
    }
}
