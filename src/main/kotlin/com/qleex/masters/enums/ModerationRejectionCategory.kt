package com.qleex.masters.enums

/**
 * Closed taxonomy of reasons an admin can reject or block a master profile.
 *
 * Sent by the admin frontend as a `<Select>` value alongside a free-text note;
 * the backend re-validates that the value is a member of this enum (never trust
 * the client). `OTHER` exists as an escape hatch but still requires a note.
 */
enum class ModerationRejectionCategory {
    PHOTO_QUALITY,
    STOCK_OR_NOT_OWN_PHOTO,
    CONTACT_INFO_IN_PROFILE,
    INCOMPLETE_PROFILE,
    WRONG_CATEGORY,
    INAPPROPRIATE_CONTENT,
    PROHIBITED_OR_UNLICENSED_SERVICE,
    SUSPECTED_FRAUD,
    OTHER,
}
