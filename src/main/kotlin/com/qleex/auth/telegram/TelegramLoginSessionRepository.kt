package com.qleex.auth.telegram

import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.UUID

interface TelegramLoginSessionRepository : JpaRepository<TelegramLoginSession, UUID> {

    fun findBySessionTokenAndStatusNotAndExpiresAtAfter(
        sessionToken: String,
        excludeStatus: TelegramLoginStatus,
        now: Instant,
    ): TelegramLoginSession?

    fun findBySessionToken(sessionToken: String): TelegramLoginSession?
}
