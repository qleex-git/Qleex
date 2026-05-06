package com.qleex.masters

import com.qleex.bot.TelegramBotClient
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.delivery.EmailDeliveryService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant

/**
 * Daily T-7 reminder: «через неделю промо-период с 0% заканчивается, дальше — стандартные 5%».
 *
 * Runs at 09:00 server time, picks masters whose [MasterProfile.feePromotionEndsAt]
 * falls in the (now+6d, now+7d] window AND who haven't been reminded yet
 * ([MasterProfile.feePromotionT7SentAt] is null). Sets the flag on each master
 * after dispatch so a re-run on the same day is a no-op.
 *
 * Like other retention-class jobs in the codebase, this is **not** gated behind
 * `app.payments.enabled` — masters that were granted a promo while payments
 * were enabled still need their reminder when the flag is later flipped off.
 */
@Component
class FeePromotionExpiryScheduler(
    private val masterRepository: MasterProfileRepository,
    private val contactResolver: UserContactResolver,
    private val emailDelivery: EmailDeliveryService,
    @Qualifier("masterBotClient") private val masterBot: TelegramBotClient,
    private val executor: ScheduledJobExecutor,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(cron = "0 0 9 * * *")
    fun runT7Reminder() {
        executor.execute(
            JobConfig(
                name = "fee-promotion-t7-reminder",
                lockLease = Duration.ofMinutes(5),
                jobCategory = JobCategory.RETENTION,
                batchSize = 200,
                failureMode = FailureMode.CONTINUE_PER_ITEM,
            ),
        ) {
            sendReminders()
        }
    }

    @Transactional
    fun sendReminders(): Int {
        val now = Instant.now(clock)
        val from = now.plus(Duration.ofDays(6))
        val to = now.plus(Duration.ofDays(7))
        val masters = masterRepository.findPromoEndingInWindow(from, to)
        if (masters.isEmpty()) return 0

        var notified = 0
        masters.forEach { master ->
            try {
                deliverOne(master, now)
                master.feePromotionT7SentAt = now
                masterRepository.save(master)
                notified++
            } catch (e: Exception) {
                // CONTINUE_PER_ITEM: log and move on; flag stays null, next run retries.
                log.warn("fee_promo_t7: delivery failed for master={}, will retry tomorrow: {}", master.id, e.message)
            }
        }
        log.info("fee_promo_t7: notified {}/{} masters", notified, masters.size)
        return notified
    }

    private fun deliverOne(master: com.qleex.masters.entity.MasterProfile, now: Instant) {
        val user = master.user
        val daysLeft = Duration.between(now, master.feePromotionEndsAt!!).toDays().coerceAtLeast(1)
        val rate = master.platformFeePercent.stripTrailingZeros().toPlainString()

        // Telegram (master bot, if linked).
        user.telegramMasterChatId?.let { chatId ->
            if (masterBot.isConfigured) {
                val tgBody = """
                    <b>Промо-период скоро закончится</b>

                    Через $daysLeft дн. ваш 0%-промо завершится. Дальше комиссия Qleex составит $rate%.
                    Спасибо что вы с нами с самого начала!
                """.trimIndent()
                masterBot.sendMessage(chatId, tgBody)
            }
        }

        // Email.
        val email = contactResolver.resolveVerifiedContacts(user.id!!).email
        if (email != null) {
            val subject = "Промо-период с 0% комиссией заканчивается через неделю"
            val body = """
                Здравствуйте, ${master.displayName}.

                Через $daysLeft дн. завершится ваш 0%-промо период. После этого комиссия Qleex
                на каждой успешной записи составит $rate%.

                Никаких действий с вашей стороны не требуется — переход произойдёт автоматически.
                Если у вас есть вопросы — ответьте на это письмо.

                Команда Qleex
            """.trimIndent()
            emailDelivery.send(
                to = email,
                subject = subject,
                htmlBody = body.replace("\n", "<br/>"),
                plainBody = body,
                eventType = "fee_promotion_t7",
            )
        }
    }
}
