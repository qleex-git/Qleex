package com.qlee.users.repository

import com.qlee.users.entity.TelegramLinkToken
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.UUID

interface TelegramLinkTokenRepository : JpaRepository<TelegramLinkToken, UUID> {
    fun findByTokenAndUsedAtIsNullAndExpiresAtAfter(token: String, now: Instant): TelegramLinkToken?
}
