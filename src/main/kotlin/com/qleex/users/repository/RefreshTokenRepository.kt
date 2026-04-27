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
     * Удаляет refresh-токены с истёкшим [expiresAt] раньше [now].
     * Запускается DataRetentionScheduler — expired RT нельзя восстановить, хранить нет смысла.
     */
    @Modifying
    @Query("DELETE FROM RefreshToken rt WHERE rt.expiresAt < :now")
    fun deleteExpiredBefore(@Param("now") now: Instant): Int
}
