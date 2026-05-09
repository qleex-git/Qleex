package com.qleex.masters

import com.qleex.bot.TelegramBotClient
import com.qleex.common.scheduling.FailureMode
import com.qleex.common.scheduling.JobCategory
import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.consent.ConsentService
import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.notifications.contact.UserContactResolver
import com.qleex.notifications.delivery.EmailDeliveryService
import com.qleex.notifications.transport.ConfigurationSet
import com.qleex.notifications.transport.OutgoingEmail
import com.qleex.notifications.transport.postbox.PostboxProperties
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.util.HtmlUtils
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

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
    private val consentService: ConsentService,
    private val postboxProperties: PostboxProperties,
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
            sendFeePromotionEmail(userId, master, email, subject, htmlBody, plainBody)
        }
    }

    /**
     * Builds an [OutgoingEmail] with the eight compliance headers and an explicit
     * [ConfigurationSet] picked from the master's effective ANALYTICS consent —
     * mirrors the canonical pattern in `BookingEmailSmsNotificationHandler.sendVia`.
     *
     * Audit-2026-05-09 finding B4: the legacy 5-arg `EmailDeliveryService.send`
     * always tags messages with `TRANSACTIONAL_UNTRACKED` regardless of consent.
     * Today that's safe (no tracking → no leak), but it inverts the email-contract
     * invariant 1 (caller is responsible for the consent gate). Making the gate
     * explicit at the call-site stops a future copy-of-this-pattern from silently
     * enabling tracking on a different scheduler.
     *
     * Locale is master's `preferredLanguage`. Unsubscribe URL is a static legal
     * link — `fee_promotion_t7` is a one-shot per-master event before launch and
     * doesn't have a `SuppressionCategory` (cf. OtpEmailService for the same
     * static-URL pattern). When the category list grows post-launch, swap to a
     * tokenised URL via `UnsubscribeTokenService`.
     */
    private fun sendFeePromotionEmail(
        userId: UUID,
        master: com.qleex.masters.entity.MasterProfile,
        recipientEmail: String,
        subject: String,
        htmlBody: String,
        plainBody: String,
    ) {
        val deliveryId = UUID.randomUUID()
        val template = "fee_promotion_t7"
        // Localised X-Qleex-Locale header for analytics segmentation. Body text
        // is currently RU-only (see plainBody / htmlBody construction in
        // deliverOne), so locale=en for an EN master will mark the row as EN
        // even though content is RU — this is acceptable interim until the
        // template is fully translated; the header reflects the recipient's
        // preference truthfully so post-launch analytics can spot the gap.
        // Phase 4-5 review (kotlin-reviewer MEDIUM): previously hard-coded "ru".
        val locale = master.user.preferredLanguage.tag
        val unsubscribeUrl = "https://qleex.com/legal/email-types#fee-promotion"
        val unsubscribeMailto = "mailto:unsubscribe@qleex.com?subject=Unsubscribe%20$template"

        // Privacy gate (email-templating contract invariant 1): pick TRACKED
        // configuration set ONLY when ANALYTICS consent is FULL. Postbox emits
        // Open/Click events to Logging exclusively for the tracked set, so this
        // conditional is the second line of enforcement on top of the per-event
        // EmailEngagementService.recordIfConsented check.
        val configurationSet = if (
            consentService.getEffectiveAnalyticsMode(userId, deviceId = null) == AnalyticsConsentMode.FULL
        ) {
            ConfigurationSet.TRANSACTIONAL_TRACKED
        } else {
            ConfigurationSet.TRANSACTIONAL_UNTRACKED
        }

        val outgoing = OutgoingEmail(
            deliveryId = deliveryId,
            to = recipientEmail,
            from = "${postboxProperties.defaultFromName} <${postboxProperties.defaultFromAddress}>",
            replyTo = postboxProperties.replyToAddress,
            subject = subject,
            htmlBody = htmlBody,
            plainBody = plainBody,
            headers = mapOf(
                "List-Unsubscribe" to "<$unsubscribeUrl>, <$unsubscribeMailto>",
                "List-Unsubscribe-Post" to "List-Unsubscribe=One-Click",
                // RFC 3834: this is a scheduler-driven T-7 reminder (cron at 09:00, no user
                // action triggers it) → auto-generated is the correct tag, not auto-replied.
                "Auto-Submitted" to "auto-generated",
                "X-Auto-Response-Suppress" to "All",
                "Precedence" to "bulk",
                "Message-ID" to "<$deliveryId@qleex.com>",
                "X-Qleex-Template" to template,
                "X-Qleex-Locale" to locale,
            ),
            tags = mapOf(
                "template" to template,
                "locale" to locale,
                "deliveryId" to deliveryId.toString(),
            ),
            configurationSet = configurationSet,
        )
        emailDelivery.send(outgoing, "fee_promotion_t7")
    }
}
