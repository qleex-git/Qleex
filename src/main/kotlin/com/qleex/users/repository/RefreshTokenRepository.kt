package com.qleex.users.repository

import com.qleex.users.entity.RefreshToken
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface RefreshTokenRepository : JpaRepository<RefreshToken, UUID> {
    fun findByTokenHash(tokenHash: String): RefreshToken?
    fun deleteAllByUserId(userId: UUID)

    /**
     * PR-10 — feeds [com.qleex.notifications.email.NewDeviceLoginNotifier] which
     * fires the security alert exactly when the freshly-saved RT for `deviceId`
     * is the only one we've ever stored for this (user, deviceId) pair.
     * Called AFTER `saveRefreshToken` so the just-inserted row is included in
     * the count: count == 1 → first time on this device → notify; count >= 2 →
     * recurring login on a known device → silent.
     */
    fun countByUserIdAndDeviceId(userId: UUID, deviceId: String): Long

    /**
     * Удаляет refresh-токены с истёкшим [expiresAt] раньше [now].
     * Запускается DataRetentionScheduler — expired RT нельзя восстановить, хранить нет смысла.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM RefreshToken rt WHERE rt.expiresAt < :now")
    fun deleteExpiredBefore(@Param("now") now: Instant): Int

    /** V68 — lookup by stable per-session UUID (used for `/me/sessions` matching + metadata bumps). */
    fun findBySessionId(sessionId: UUID): RefreshToken?

    /**
     * Rows for ([userId], [deviceId]), newest first — feeds the "a re-login on a
     * known device continues its session" rule in
     * [com.qleex.auth.RefreshTokenIssuer.saveRefreshToken]. Ordered by `createdAt`
     * (not `lastUsedAt`, which is NULL until the first refresh).
     */
    @Query(
        "SELECT rt FROM RefreshToken rt WHERE rt.user.id = :userId AND rt.deviceId = :deviceId " +
            "ORDER BY rt.createdAt DESC",
    )
    fun findByUserIdAndDeviceIdNewestFirst(
        @Param("userId") userId: UUID,
        @Param("deviceId") deviceId: String,
    ): List<RefreshToken>

    /** Active session list for [userId], freshest first. */
    fun findAllByUserIdOrderByLastUsedAtDesc(userId: UUID): List<RefreshToken>

    /** Most recent activity timestamp across a user's live sessions — the access-review "last login". */
    @Query("SELECT MAX(rt.lastUsedAt) FROM RefreshToken rt WHERE rt.user.id = :userId")
    fun findLastUsedAtByUserId(@Param("userId") userId: UUID): Instant?

    /** Bulk-revoke every RT for [userId] EXCEPT the one identified by [keepSessionId]. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM RefreshToken rt WHERE rt.user.id = :userId AND rt.sessionId <> :keepSessionId")
    fun deleteByUserIdExceptSession(@Param("userId") userId: UUID, @Param("keepSessionId") keepSessionId: UUID): Int

    /**
     * Device-scoped revoke: delete every RT row for ([userId], [deviceId]) EXCEPT the current
     * session ([keepSessionId]). The /me/sessions list shows one (deduplicated) row per device,
     * but re-logins leave hidden sibling rows for the same device — revoking the device must
     * remove them all, or the device reappears in the list on the next read.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM RefreshToken rt WHERE rt.user.id = :userId AND rt.deviceId = :deviceId AND rt.sessionId <> :keepSessionId")
    fun deleteByUserIdAndDeviceIdExceptSession(
        @Param("userId") userId: UUID,
        @Param("deviceId") deviceId: String,
        @Param("keepSessionId") keepSessionId: UUID,
    ): Int
}
