package com.qleex.auth.telegram

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/**
 * Удаляет Telegram-login сессии старше [cutoff].
 *
 * См. [com.qleex.auth.otp.OtpCodeCleanupService] — тот же паттерн (architecture boundary +
 * transactional context для @Modifying JPQL).
 */
@Service
class TelegramSessionCleanupService(
    private val telegramLoginSessionRepository: TelegramLoginSessionRepository,
) {
    @Transactional
    fun deleteCreatedBefore(cutoff: Instant): Int =
        telegramLoginSessionRepository.deleteCreatedBefore(cutoff)
}
