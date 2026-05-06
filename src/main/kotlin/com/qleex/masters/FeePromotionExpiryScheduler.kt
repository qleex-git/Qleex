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
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.util.HtmlUtils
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
 * Each master is processed inside its own short [TransactionTemplate.execute]
 * block. This has two purposes:
 *   1. A slow Telegram or SMTP call on master N does not hold a single umbrella
 *      transaction open across the whole batch — so the executor's lock lease
 *      stays comfortable even if external systems stall.
 *   2. The repository query uses `JOIN FETCH m.user`, but Hibernate still
 *      requires an active session whenever JPA writes back the new
 *      `feePromotionT7SentAt` value. Each per-master tx opens that session.
 *
 * Like other retention-class jobs in the codebase, this is **not** gated behind
 * `app.payments.enabled` — masters granted a promo while payments were on still
 * need their reminder if the flag is later flipped off (see
 * `feedback_no_gate_retention.md`).
 */
@Component
class FeePromotionExpiryScheduler(
    private val masterRepository: MasterProfileRepository,
    private val contactResolver: UserContactResolver,
    private val emailDelivery: EmailDeliveryService,
    @Qualifier("masterBotClient") private val masterBot: TelegramBotClient,
    private val executor: ScheduledJobExecutor,
    private val transactionTemplate: TransactionTemplate,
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

    fun sendReminders(): Int {
        val now = Instant.now(clock)
        val from = now.plus(Duration.ofDays(6))
        val to = now.plus(Duration.ofDays(7))
        // Read-only fetch can run in the default Spring transaction (or none —
        // Hibernate uses an implicit read-tx). The fetched entities are detached
        // before the per-master loop opens its own write tx, but JOIN FETCH on
        // user means lazy traversal won't trigger a session reload.
        val masters = masterRepository.findPromoEndingInWindow(from, to)
        if (masters.isEmpty()) return 0

        var notified = 0
        masters.forEach { master ->
            try {
                processOne(master, now)
                notified++
            } catch (e: Exception) {
                // CONTINUE_PER_ITEM: log and move on; flag stays null, next run retries.
                log.warn(
                    "fee_promo_t7: delivery failed for master={}, will retry tomorrow: {}",
                    master.id,
                    e.message,
                )
            }
        }
        log.info("fee_promo_t7: notified {}/{} masters", notified, masters.size)
        return notified
    }

    private fun processOne(master: com.qleex.masters.entity.MasterProfile, now: Instant) {
        // Re-check the deadline AT delivery time. The query filtered for non-null
        // already, but admin could clear the promo between fetch and dispatch
        // — bail out cleanly instead of throwing on the previous `!!`.
        val endsAt = master.feePromotionEndsAt ?: return
        deliverOne(master, endsAt, now)
        // Per-master write tx: re-attaches the entity, sets the flag, commits.
        // Deliberately NOT inside a single batch tx — see class KDoc.
        transactionTemplate.execute {
            val managed = masterRepository.findById(master.id!!).orElse(null) ?: return@execute
            managed.feePromotionT7SentAt = now
            masterRepository.save(managed)
        }
    }

    private fun deliverOne(
        master: com.qleex.masters.entity.MasterProfile,
        endsAt: Instant,
        now: Instant,
    ) {
        val user = master.user
        val userId = requireNotNull(user.id) { "Persisted User must have non-null id" }
        val daysLeft = Duration.between(now, endsAt).toDays().coerceAtLeast(1)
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

        // Email. displayName is master-controlled — escape before HTML interpolation.
        val email = contactResolver.resolveVerifiedContacts(userId).email
        if (email != null) {
            val safeName = HtmlUtils.htmlEscape(master.displayName)
            val subject = "Промо-период с 0% комиссией заканчивается через неделю"
            val plainBody = """
                Здравствуйте, ${master.displayName}.

                Через $daysLeft дн. завершится ваш 0%-промо период. После этого комиссия Qleex
                на каждой успешной записи составит $rate%.

                Никаких действий с вашей стороны не требуется — переход произойдёт автоматически.
                Если у вас есть вопросы — ответьте на это письмо.

                Команда Qleex
            """.trimIndent()
            val htmlBody = """
                Здравствуйте, $safeName.

                Через $daysLeft дн. завершится ваш 0%-промо период. После этого комиссия Qleex
                на каждой успешной записи составит $rate%.

                Никаких действий с вашей стороны не требуется — переход произойдёт автоматически.
                Если у вас есть вопросы — ответьте на это письмо.

                Команда Qleex
            """.trimIndent().replace("\n", "<br/>")
            emailDelivery.send(
                to = email,
                subject = subject,
                htmlBody = htmlBody,
                plainBody = plainBody,
                eventType = "fee_promotion_t7",
            )
        }
    }
}
