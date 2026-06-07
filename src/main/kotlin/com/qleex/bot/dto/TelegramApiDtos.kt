package com.qleex.bot.dto

import com.fasterxml.jackson.annotation.JsonProperty

/**
 * Top-level Telegram Bot API envelope for getUpdates.
 *
 * F56: When `ok = false`, Telegram returns `error_code` (HTTP-style int)
 * and `description` (human-readable). Capturing them here lets the poller
 * distinguish recoverable failures (HTTP 429 + retry_after, 5xx) from
 * fatal misconfig (401 wrong token, 404 bot revoked) instead of treating
 * every `ok=false` identically.
 */
data class TelegramUpdatesResponse(
    val ok: Boolean,
    val result: List<TelegramUpdate> = emptyList(),
    @JsonProperty("error_code") val errorCode: Int? = null,
    val description: String? = null,
    val parameters: TelegramResponseParameters? = null,
)

data class TelegramResponseParameters(
    @JsonProperty("retry_after") val retryAfter: Int? = null,
    @JsonProperty("migrate_to_chat_id") val migrateToChatId: Long? = null,
)

data class TelegramUpdate(
    @JsonProperty("update_id") val updateId: Long,
    val message: TelegramMessage? = null,
)

data class TelegramMessage(
    @JsonProperty("message_id") val messageId: Long,
    val from: TelegramUser? = null,
    val chat: TelegramChat,
    val text: String? = null,
    // Present when the user taps a `request_contact` keyboard button (phone share).
    val contact: TelegramContact? = null,
)

data class TelegramUser(
    val id: Long,
    @JsonProperty("is_bot") val isBot: Boolean = false,
    val username: String? = null,
)

data class TelegramContact(
    @JsonProperty("phone_number") val phoneNumber: String,
    // Telegram populates `user_id` ONLY when the contact is the sender's OWN
    // (shared via `request_contact`). Absent for a forwarded / manually-attached
    // contact — we use that to reject non-self phone shares.
    @JsonProperty("user_id") val userId: Long? = null,
    @JsonProperty("first_name") val firstName: String? = null,
)

data class TelegramChat(
    val id: Long,
    val type: String,
)
