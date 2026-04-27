package com.qleex.auth.otp

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Удаляет OTP-коды старше [cutoff].
 *
 * Тонкий wrapper над [OtpCodeRepository] существует для:
 *  1. Соблюдения арх-правила «schedulers must not depend on repositories» (см. ArchitectureTest).
 *  2. Обеспечения transactional context для @Modifying JPQL (Spring Data JPA требует
 *     активную транзакцию для bulk-delete).
 */
@Service
class OtpCodeCleanupService(
    private val otpCodeRepository: OtpCodeRepository,
) {
    @Transactional
    fun deleteCreatedBefore(cutoff: Instant): Int =
        otpCodeRepository.deleteCreatedBefore(cutoff)
}
