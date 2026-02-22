package com.qlee.masters.dto

import com.qlee.masters.entity.MasterProfile
import java.util.UUID

data class MasterProfileSummaryDto(
    val id: UUID,
    val displayName: String,
    val avatarUrl: String?,
    val city: String,
    val serviceCount: Int,
) {
    companion object {
        fun from(profile: MasterProfile, serviceCount: Int) = MasterProfileSummaryDto(
            id = profile.id!!,
            displayName = profile.displayName,
            avatarUrl = profile.avatarUrl,
            city = profile.city,
            serviceCount = serviceCount,
        )
    }
}
