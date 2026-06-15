package com.qleex.admin.dto

import com.qleex.masters.entity.MasterProfile
import java.time.Instant
import java.util.UUID

/**
 * One row in the admin master-moderation queue. Lightweight — the queue table
 * shows enough to triage (who, where, when submitted, completeness) without
 * loading the full profile; the admin opens the public preview for detail.
 */
data class AdminMasterModerationDto(
    val id: UUID,
    val userId: UUID,
    val displayName: String,
    val city: String,
    val avatarUrl: String?,
    val bio: String?,
    val slug: String?,
    val moderationStatus: String,
    val moderationReasonCategory: String?,
    val moderationReasonNote: String?,
    val submittedAt: Instant?,
    val moderatedAt: Instant?,
    val profileCompleteness: Int,
    val createdAt: Instant,
) {
    companion object {
        fun from(p: MasterProfile) = AdminMasterModerationDto(
            id = p.id!!,
            userId = p.user.id!!,
            displayName = p.displayName,
            city = p.city,
            avatarUrl = p.avatarUrl,
            bio = p.bio,
            slug = p.slug,
            moderationStatus = p.moderationStatus.name,
            moderationReasonCategory = p.moderationReasonCategory?.name,
            moderationReasonNote = p.moderationReasonNote,
            submittedAt = p.submittedAt,
            moderatedAt = p.moderatedAt,
            profileCompleteness = p.profileCompletenessPercent,
            createdAt = p.createdAt,
        )
    }
}
