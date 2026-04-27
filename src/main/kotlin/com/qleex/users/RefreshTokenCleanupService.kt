package com.qleex.users

import com.qleex.users.repository.RefreshTokenRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant

/**
 * Удаляет refresh-токены с истёкшим [expiresAt].
 *
 * Тонкий wrapper над [RefreshTokenRepository] существует для:
 *  1. Соблюдения арх-правила «schedulers must not depend on repositories» (см. ArchitectureTest).
 *  2. Обеспечения transactional context для @Modifying JPQL.
 *
 * Принимает [Clock] вместо external `now: Instant`, чтобы исключить privilege-abuse vector
 * (caller passing Instant.MAX → wipe all RTs).
 */
@Service
class RefreshTokenCleanupService(
    private val refreshTokenRepository: RefreshTokenRepository,
    private val clock: Clock,
) {
    @Transactional
    fun deleteExpired(): Int = refreshTokenRepository.deleteExpiredBefore(Instant.now(clock))
}
