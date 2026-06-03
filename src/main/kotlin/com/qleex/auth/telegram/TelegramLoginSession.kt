package com.qleex.auth.telegram

import com.qleex.bot.BotContext
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "telegram_login_sessions")
class TelegramLoginSession(
    @Column(name = "session_token", unique = true, nullable = false)
    val sessionToken: String,

    @Column(name = "telegram_user_id")
    var telegramUserId: Long? = null,

    @Column(name = "telegram_chat_id")
    var telegramChatId: Long? = null,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: TelegramLoginStatus = TelegramLoginStatus.PENDING,

    @Enumerated(EnumType.STRING)
    @Column(name = "bot_context", nullable = false)
    var botContext: BotContext = BotContext.CLIENT,

    @Column(name = "expires_at", nullable = false)
    val expiresAt: Instant,

    // No Instant.now() default — callers pass a Clock-derived value (testable).
    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
