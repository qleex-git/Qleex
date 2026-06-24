package com.qleex.admin.dto

import com.qleex.masters.enums.ModerationRejectionCategory
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/**
 * Admin reject/block request body. `category` must be a member of
 * [ModerationRejectionCategory] (Jackson enum binding rejects unknown values →
 * 400); `note` is required non-blank (the service trims + re-validates, never
 * trusting the client). Bounded at 1000 chars — the note is echoed back to the
 * master (e.g. in the support mailto on MasterModerationAlert), so an unbounded
 * TEXT note could break their email client.
 */
data class ModerateMasterDto(
    val category: ModerationRejectionCategory,
    @field:NotBlank(message = "Комментарий модератора обязателен")
    @field:Size(max = 1000, message = "Комментарий слишком длинный (макс. 1000 символов)")
    val note: String,
)
