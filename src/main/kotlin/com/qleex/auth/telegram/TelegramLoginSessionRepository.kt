package com.qleex.auth.telegram

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface TelegramLoginSessionRepository : JpaRepository<TelegramLoginSession, UUID> {

    fun findBySessionTokenAndStatusNotAndExpiresAtAfter(
        sessionToken: String,
        excludeStatus: TelegramLoginStatus,
        now: Instant,
    ): TelegramLoginSession?

    fun findBySessionToken(sessionToken: String): TelegramLoginSession?

    /**
     * Удаляет Telegram-login сессии, созданные ранее [cutoff].
     * Используется DataRetentionScheduler — деплинк-сессии короткоживущие (5 мин TTL),
     * после 7 дней токен бесполезен и должен быть удалён по 152-ФЗ.
     */
    @Modifying
    @Query("DELETE FROM TelegramLoginSession s WHERE s.createdAt < :cutoff")
    fun deleteCreatedBefore(@Param("cutoff") cutoff: Instant): Int
}
