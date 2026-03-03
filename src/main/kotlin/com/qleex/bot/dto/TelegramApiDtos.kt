package com.qleex.bot.dto

import com.fasterxml.jackson.annotation.JsonProperty

data class TelegramUpdatesResponse(
    val ok: Boolean,
    val result: List<TelegramUpdate> = emptyList(),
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
)

data class TelegramUser(
    val id: Long,
    @JsonProperty("is_bot") val isBot: Boolean = false,
    val username: String? = null,
)

data class TelegramChat(
    val id: Long,
    val type: String,
)
