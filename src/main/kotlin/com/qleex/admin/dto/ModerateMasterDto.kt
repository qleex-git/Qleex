package com.qleex.admin.dto

import com.qleex.masters.enums.ModerationRejectionCategory
import jakarta.validation.constraints.NotBlank

/**
 * Admin reject/block request body. `category` must be a member of
 * [ModerationRejectionCategory] (Jackson enum binding rejects unknown values →
 * 400); `note` is required non-blank (the service trims + re-validates, never
 * trusting the client).
 */
data class ModerateMasterDto(
    val category: ModerationRejectionCategory,
    @field:NotBlank(message = "Комментарий модератора обязателен")
    val note: String,
)
