package com.qleex.favorites.dto

import java.util.UUID

data class FavoriteMilestoneData(
    val masterId: UUID,
    val masterChatId: Long?,
    val milestone: Int,
    val masterDisplayName: String,
)
