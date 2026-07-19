package com.qleex.bot

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bookings.recurring.dto.RecurringSeriesEventData
import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.AbandonedBookingRecoveryEventData
import com.qleex.common.outbox.AftercareEventData
import com.qleex.common.outbox.BirthdayGreetingEventData
import com.qleex.common.outbox.BookingMovedEventData
import com.qleex.common.outbox.DailySummaryEventData
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.favorites.dto.FavoriteMilestoneData
import com.qleex.notifications.content.DeepLinkBuilder
import com.qleex.notifications.content.NotificationContentBuilder.RecipientRole
import com.qleex.payments.PaymentDisplayFormatter
import com.qleex.payments.PaymentDisplayFormatter.PaymentLineContext
import com.qleex.payments.dto.TipEventData
import com.qleex.reviews.dto.ReviewReplyEventData
import com.qleex.users.entity.User
import com.qleex.waitlist.dto.WaitlistNotificationData
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

@Service
class NotificationService(
    @Qualifier("clientBotClient") private val clientBot: TelegramBotClient,
    @Qualifier("masterBotClient") private val masterBot: TelegramBotClient,
    private val deepLinkBuilder: DeepLinkBuilder,
) {
    private val log = LoggerFactory.getLogger(NotificationService::class.java)
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

    /** Escape user-controlled strings before interpolation into Telegram HTML messages. */
    private fun e(text: String): String =
        text.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

    private fun resolveZoneOrUtc(timezone: String): ZoneId =
        try { ZoneId.of(timezone) } catch (_: Exception) { ZoneOffset.UTC }

    private fun formatDateTime(instant: Instant, timezone: String): String =
        dateTimeFormatter.withZone(resolveZoneOrUtc(timezone)).format(instant)

    private fun paymentLine(
        data: BookingNotificationData,
        context: PaymentLineContext = PaymentLineContext.PRE_VISIT,
    ): String =
        PaymentDisplayFormatter.formatPaymentLine(
            data.priceKopecks, data.paymentMode, data.depositPercent, context
        )?.let { "\nОплата: $it" } ?: ""

    private fun serviceLine(data: BookingNotificationData): String {
        val num = data.bookingNumber?.let { "№$it · " } ?: ""
        return "${num}Услуга: ${e(data.serviceName)}"
    }

    fun notifyMasterNewBooking(data: BookingNotificationData) {
        val requestLine = data.clientRequest?.let { "\n\nПожелание: ${e(it)}" } ?: ""
        val text = """
            <b>Новая запись!</b>

            ${serviceLine(data)}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data)}$requestLine

            Подтвердите или отмените запись в приложении.
        """.trimIndent()
        sendToMasterWithLink(data.masterChatId, text, data.bookingId)
        log.debug("Notified master (chatId={}) about new booking", data.masterChatId)
    }

    fun notifyClientBookingConfirmed(data: BookingNotificationData) {
        val text = """
            <b>Запись подтверждена!</b>

            Мастер: ${e(data.masterDisplayName)}
            ${serviceLine(data)}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data)}

            Ждём вас!
        """.trimIndent()
        sendToClientWithLink(data.clientChatId, text, data.bookingId)
        log.debug("Notified client (chatId={}) about confirmed booking", data.clientChatId)
    }

    fun notifyBookingCancelled(data: BookingNotificationData) {
        val reason = data.cancelReason?.let { " Причина: ${e(it)}" } ?: ""

        when (data.cancelledBy) {
            CancelledBy.CLIENT -> {
                val masterChatId = data.masterChatId ?: return
                val lateLabel = if (data.isLateCancellation) "\n<i>Поздняя отмена</i>" else ""
                val paymentContext = if (data.isLateCancellation)
                    PaymentLineContext.LATE_CANCEL_OR_NO_SHOW
                else
                    PaymentLineContext.POST_VISIT
                val text = """
                    <b>Запись отменена клиентом.</b>

                    ${serviceLine(data)}
                    Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data, paymentContext)}$reason$lateLabel
                """.trimIndent()
                sendToMasterWithLink(masterChatId, text, data.bookingId)
            }
            CancelledBy.MASTER -> {
                val clientChatId = data.clientChatId ?: return
                val text = """
                    <b>Запись отменена мастером.</b>

                    Мастер: ${e(data.masterDisplayName)}
                    ${serviceLine(data)}
                    Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data, PaymentLineContext.POST_VISIT)}$reason
                """.trimIndent()
                sendToClientWithLink(clientChatId, text, data.bookingId)
            }
            CancelledBy.SYSTEM -> {
                data.clientChatId?.let { chatId ->
                    sendToClientWithLink(
                        chatId,
                        "Ваша запись на ${formatDateTime(data.startsAt, data.masterTimezone)} была отменена системой.",
                        data.bookingId,
                    )
                }
            }
            null -> return
        }
        log.debug("Notified about cancellation")
    }

    fun notifyClientBookingCompleted(data: BookingNotificationData) {
        val text = """
            <b>Визит завершён!</b>

            Мастер: ${e(data.masterDisplayName)}
            ${serviceLine(data)}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data, PaymentLineContext.POST_VISIT)}

            Откройте приложение, чтобы оценить визит
        """.trimIndent()
        sendToClientWithLink(data.clientChatId, text, data.bookingId)
        log.debug("Notified client (chatId={}) about completed booking", data.clientChatId)
    }

    fun notifyMasterBookingNoShow(data: BookingNotificationData) {
        val text = """
            <b>Неявка клиента</b>

            ${serviceLine(data)}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data, PaymentLineContext.LATE_CANCEL_OR_NO_SHOW)}
        """.trimIndent()
        sendToMasterWithLink(data.masterChatId, text, data.bookingId)
        log.debug("Notified master (chatId={}) about no-show", data.masterChatId)
    }

    fun notifyMasterArrivalReminder(data: BookingNotificationData) {
        val text = """
            <b>Клиент ещё не отмечен!</b>

            ${serviceLine(data)}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}

            Отметьте приход клиента в приложении.
        """.trimIndent()
        sendToMasterWithLink(data.masterChatId, text, data.bookingId)
        log.debug("Sent arrival reminder to master (chatId={})", data.masterChatId)
    }

    fun notifyMasterCompleteReminder(data: BookingNotificationData) {
        val text = """
            <b>Завершите визит!</b>

            ${serviceLine(data)}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}

            Не забудьте завершить визит в приложении.
        """.trimIndent()
        sendToMasterWithLink(data.masterChatId, text, data.bookingId)
        log.debug("Sent complete reminder to master (chatId={})", data.masterChatId)
    }

    fun notifyAutoNoShow(data: BookingNotificationData) {
        val text = """
            <b>Неявка клиента</b>

            ${serviceLine(data)}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data, PaymentLineContext.LATE_CANCEL_OR_NO_SHOW)}

            Запись автоматически отмечена как неявка.
        """.trimIndent()
        sendToMasterWithLink(data.masterChatId, text, data.bookingId)
        log.debug("Notified master (chatId={}) about auto no-show", data.masterChatId)
    }

    fun notifyReminder(data: BookingNotificationData, hoursAhead: Int) {
        val timeLabel = if (hoursAhead == 1) "1 час" else "$hoursAhead часов"

        // Client reminder — no CRM data (privacy contract)
        val clientText = """
            <b>Напоминание!</b> Через $timeLabel у вас запись.

            Мастер: ${e(data.masterDisplayName)}
            ${serviceLine(data)}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data)}
        """.trimIndent()
        sendToClientWithLink(data.clientChatId, clientText, data.bookingId)

        // Master reminder — enriched with CRM
        val crmLines = buildString {
            if (!data.clientName.isNullOrBlank()) append("\nКлиент: ${e(data.clientName)}")
            if (!data.clientAlert.isNullOrBlank()) append("\n⚠️ ${e(data.clientAlert)}")
            if (!data.lastVisitNotes.isNullOrBlank()) append("\n📝 Прошлый визит: ${e(data.lastVisitNotes)}")
        }
        val masterText = """
            <b>Напоминание!</b> Через $timeLabel запись.

            ${serviceLine(data)}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data)}$crmLines
        """.trimIndent()
        sendToMasterWithLink(data.masterChatId, masterText, data.bookingId)

        log.debug("Sent {}h reminder", hoursAhead)
    }

    fun notifyMasterNewReview(data: BookingNotificationData) {
        val text = """
            <b>Новый отзыв!</b>

            Клиент оставил отзыв за услугу "${e(data.serviceName)}".
            Откройте приложение, чтобы ответить.
        """.trimIndent()
        sendToMasterWithLink(data.masterChatId, text, data.bookingId)
        log.debug("Notified master (chatId={}) about new review", data.masterChatId)
    }

    /**
     * Post-visit review prompt (C1). Direct send (mirrors notifyMasterNewReview);
     * the dispatch gate is applied upstream in ReviewRequestScheduler so this only
     * runs after a SEND decision. Deep-links to the client's booking detail where
     * the review form lives.
     */
    fun notifyClientReviewRequest(data: BookingNotificationData) {
        val chatId = data.clientChatId ?: return
        if (!clientBot.isConfigured) {
            log.warn("tg_notify_skipped: client bot not configured (clientChatId={})", chatId)
            return
        }
        val text = """
            <b>Как прошёл визит?</b>

            Поделитесь впечатлением об услуге "${e(data.serviceName)}" у мастера ${e(data.masterDisplayName)}.
            Ваш отзыв помогает другим выбрать мастера.
        """.trimIndent()
        val bookingId = data.bookingId
        if (bookingId != null) {
            val url = deepLinkBuilder.reviewLink(bookingId)
            clientBot.sendMessageWithWebAppButton(chatId, text, "Оставить отзыв", url)
        } else {
            clientBot.sendMessage(chatId, text)
        }
        log.debug("Sent review request to client (chatId={})", chatId)
    }

    fun notifyClientReviewReply(data: ReviewReplyEventData) {
        val text = """
            <b>Ответ на ваш отзыв</b>

            Мастер ${e(data.masterDisplayName)} ответил на ваш отзыв за услугу "${e(data.serviceName)}".

            Откройте приложение, чтобы посмотреть ответ.
        """.trimIndent()
        sendToClient(data.clientChatId, text)
        log.debug("Notified client (chatId={}) about review reply", data.clientChatId)
    }

    fun notifyBookingRescheduled(data: RescheduleEventData) {
        val oldTime = formatDateTime(data.oldStartsAt, data.masterTimezone)
        val newTime = formatDateTime(data.newStartsAt, data.masterTimezone)
        val payment = PaymentDisplayFormatter.formatPaymentLine(
            data.priceKopecks, data.paymentMode, data.depositPercent, PaymentLineContext.PRE_VISIT
        )?.let { "\nОплата: $it" } ?: ""

        val numTag = data.bookingNumber?.let { "№$it · " } ?: ""
        val masterText = """
            <b>Запись перенесена</b>

            ${numTag}Услуга: ${e(data.serviceName)}
            Было: $oldTime
            Стало: $newTime$payment
        """.trimIndent()
        sendToMasterWithLink(data.masterChatId, masterText, data.newBookingId)

        val clientText = """
            <b>Запись перенесена ✓</b>

            ${numTag}${e(data.serviceName)} у ${e(data.masterDisplayName)}
            Новое время: $newTime$payment
        """.trimIndent()
        sendToClientWithLink(data.clientChatId, clientText, data.newBookingId)
        log.debug("Notified about reschedule (old={}, new={})", data.oldBookingId, data.newBookingId)
    }

    /**
     * MASTER in-place move (drag-to-reschedule). The master initiated it, so only the CLIENT
     * is notified (the master sees the result in their calendar). Copy mirrors the client side
     * of [notifyBookingRescheduled]. Gated upstream by the event's `notifyClient` flag.
     */
    fun notifyBookingMoved(data: BookingMovedEventData) {
        val newTime = formatDateTime(data.newStartsAt, data.masterTimezone ?: "UTC")
        val numTag = data.bookingNumber?.let { "№$it · " } ?: ""
        val clientText = """
            <b>Запись перенесена ✓</b>

            ${numTag}${e(data.serviceName ?: "")} у ${e(data.masterDisplayName ?: "")}
            Новое время: $newTime
        """.trimIndent()
        sendToClientWithLink(data.clientChatId, clientText, data.bookingId)
        log.debug("Notified client about move (booking={})", data.bookingId)
    }

    fun notifyMasterTipReceived(data: TipEventData) {
        val text = """
            <b>Получены чаевые!</b>

            Вам оставили ${data.amountRubles}₽ за "${e(data.serviceName)}".

            Спасибо за отличную работу!
        """.trimIndent()
        sendToMaster(data.masterChatId, text)
        log.debug("Notified master (chatId={}) about tip received", data.masterChatId)
    }

    fun notifyMasterFavoriteMilestone(data: FavoriteMilestoneData) {
        val text = """
            <b>${data.milestone} клиентов добавили вас в избранное!</b>

            Вы становитесь популярнее — так держать!
            Обновите портфолио, чтобы привлечь ещё больше клиентов.
        """.trimIndent()
        sendToMaster(data.masterChatId, text)
        log.debug("Notified master about favorites milestone {}", data.milestone)
    }

    fun notifyRecurringSeriesCancelled(data: RecurringSeriesEventData) {
        val reason = data.cancellationReason ?: return
        // PR-14 review-fix HIGH-1 — share the suppression policy with the
        // email channel via SeriesCancellationReason.SUPPRESSED_REASONS.
        // Drift was previously only comment-policed (TG `else -> return` vs
        // email `else -> null`); when a new enum value was added, both
        // channels would silently drop it with no test signal. Now both
        // sites consume the same Set, so adding a new value either lands in
        // the suppressed set (one place) or gets a copy branch in both
        // consumers — and the silent-drop case requires explicit intent.
        if (reason in SeriesCancellationReason.SUPPRESSED_REASONS) return
        val reasonText = when (reason) {
            SeriesCancellationReason.MASTER_REQUEST -> "Мастер ${e(data.masterDisplayName)} отменил вашу регулярную запись"
            SeriesCancellationReason.MASTER_INACTIVE -> "Мастер ${e(data.masterDisplayName)} приостановил работу"
            SeriesCancellationReason.SERVICE_INACTIVE -> "Услуга \"${e(data.serviceName)}\" больше недоступна"
            SeriesCancellationReason.NO_SHOW_POLICY -> "Серия отменена из-за частых неявок"
            SeriesCancellationReason.UNGENERATABLE -> "Не удалось создать записи — расписание мастера изменилось"
            // Defensive default for future enum values: log and skip rather
            // than silently drop. Surfaces drift between the enum + the
            // notification sites in ops dashboards (vs the previous silent
            // `else -> return` that produced no signal).
            else -> {
                log.warn("notifyRecurringSeriesCancelled: unhandled reason={}, skipping TG send", reason)
                return
            }
        }
        val text = """
            <b>Регулярная запись отменена</b>

            $reasonText.
            Услуга: ${e(data.serviceName)}
        """.trimIndent()
        sendToClient(data.clientChatId, text)
        log.debug("Notified client about recurring series cancellation, reason={}", reason)
    }

    fun buildWaitlistDeepLink(data: WaitlistNotificationData): String =
        deepLinkBuilder.waitlistBookingLink(data.masterProfileId, data.masterSlug, data.desiredDate, data.serviceId)

    fun sendWaitlistAvailable(chatId: Long, data: WaitlistNotificationData, deepLinkUrl: String) {
        if (!clientBot.isConfigured) {
            log.warn("tg_notify_skipped: client bot not configured for waitlist (chatId={})", chatId)
            return
        }
        val text = """
            <b>Появился свободный слот!</b>

            ${e(data.serviceName)} у ${e(data.masterDisplayName)}
            Дата: ${data.desiredDate}

            Запишитесь скорее — слот не зарезервирован.
        """.trimIndent()
        clientBot.sendMessageWithWebAppButton(chatId, text, "Записаться", deepLinkUrl)
        log.debug("Sent waitlist available notification to client (chatId={})", chatId)
    }

    fun sendRebookReminder(chatId: Long, text: String, deepLinkUrl: String) {
        if (!clientBot.isConfigured) {
            log.warn("tg_notify_skipped: client bot not configured for rebook reminder (chatId={})", chatId)
            return
        }
        clientBot.sendMessageWithWebAppButton(chatId, text, "Записаться", deepLinkUrl)
        log.debug("Sent rebook reminder to client (chatId={})", chatId)
    }

    fun notifyAftercare(data: AftercareEventData) {
        val text = """
            📋 Рекомендации после визита

            ${e(data.aftercareContent)}
        """.trimIndent()
        sendToClient(data.clientChatId, text)
        log.debug("Sent aftercare to client (chatId={})", data.clientChatId)
    }

    fun notifyBirthdayToClient(data: BirthdayGreetingEventData) {
        val text = """
            🎂 С днём рождения!

            Мастер ${e(data.masterName)} поздравляет вас!
        """.trimIndent()
        sendToClient(data.clientChatId, text)
        log.debug("Sent birthday greeting to client (chatId={})", data.clientChatId)
    }

    fun notifyBirthdayToMaster(data: BirthdayGreetingEventData) {
        val text = """
            🎂 Сегодня ДР у клиента ${data.clientName?.let { e(it) } ?: "вашего клиента"}!
        """.trimIndent()
        sendToMaster(data.masterChatId, text)
        log.debug("Sent birthday reminder to master (chatId={})", data.masterChatId)
    }

    fun notifyDailySummary(data: DailySummaryEventData) {
        val zone = resolveZoneOrUtc(data.masterTimezone)
        val timeFormatter = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)

        val bookingLines = data.bookings.joinToString("\n") { b ->
            val time = timeFormatter.format(b.startsAt)
            val client = b.clientName?.let { e(it) } ?: "Клиент"
            "$time · ${b.bookingNumber} · ${e(b.serviceName)} · $client"
        }

        val firstIn = data.firstBookingStartsAt?.let { first ->
            val minutes = Duration.between(Instant.now(), first).toMinutes()
            when {
                minutes < 60 -> "через $minutes мин"
                else -> "через ${minutes / 60}ч ${minutes % 60}мин"
            }
        }
        val firstLine = firstIn?.let { "\nПервая $it" } ?: ""

        val text = """
            ☀️ Доброе утро, ${e(data.masterName)}!

            Сегодня ${data.bookingCount} записей:

            $bookingLines$firstLine
        """.trimIndent()

        sendToMaster(data.masterChatId, text)
        log.debug("Sent daily summary to master (chatId={}), {} bookings", data.masterChatId, data.bookingCount)
    }

    fun notifyAbandonedBookingRecovery(data: AbandonedBookingRecoveryEventData) {
        val zone = resolveZoneOrUtc(data.masterTimezone)
        val time = dateTimeFormatter.withZone(zone).format(data.desiredStart)
        val text = """
            Слот у ${e(data.masterName)} на $time ещё свободен!

            Услуга: ${e(data.serviceName)}

            Завершите запись
        """.trimIndent()
        sendToClient(data.clientChatId, text)
        log.debug("Sent abandoned booking recovery to client (chatId={})", data.clientChatId)
    }

    /**
     * Recipient bot scope — picks which bot connection delivers the
     * message. Wrong scope → message goes to a chat the user has not
     * started, which Telegram silently drops (no error surfaced here).
     */
    enum class BotScope { CLIENT, MASTER }

    /**
     * Send a pre-built message to a specific chat. The message is delivered
     * via [TelegramBotClient.sendMessage] which forces `parse_mode=HTML`, so
     * **the caller is responsible for HTML-escaping any user-controlled
     * substring** in [text]. Unescaped `<`, `&`, `>`, `"` will either break
     * the rendered markup or cause a Telegram HTTP 400 (silently swallowed
     * here → notification dropped). See [e] for the canonical escape helper.
     *
     * F51: [scope] selects the bot whose token owns the recipient's chat —
     * a client chat must be sent through @QleexBot, a master chat through
     * @QleexProBot. The fallback chain (try-other-on-unconfigured) only
     * helps in single-bot dev setups; in prod each chat ID is bound to
     * exactly one bot and the wrong-bot path silently drops the message.
     */
    fun sendRawTelegram(chatId: Long, text: String, scope: BotScope = BotScope.CLIENT) {
        val (primary, fallback) = when (scope) {
            BotScope.CLIENT -> clientBot to masterBot
            BotScope.MASTER -> masterBot to clientBot
        }
        if (primary.isConfigured) {
            primary.sendMessage(chatId, text)
        } else if (fallback.isConfigured) {
            log.warn(
                "tg_notify_fallback_bot: scope={} primary not configured, using fallback bot for chatId={}",
                scope, chatId,
            )
            fallback.sendMessage(chatId, text)
        } else {
            log.warn("tg_notify_skipped: no bot configured for chatId={}", chatId)
        }
    }

    fun sendAccountDeletionWarning(user: User) {
        val text = "⚠️ Запрошено удаление вашего аккаунта Qleex через 30 дней. " +
            "Если это не вы — немедленно свяжитесь с поддержкой."
        sendToClient(user.telegramClientChatId, text)
        sendToMaster(user.telegramMasterChatId, text)
        log.debug("Sent account deletion warning to user {}", user.id)
    }

    // ── V23 master-profile moderation notifications (best-effort) ────────────

    fun notifyMasterProfileApproved(masterChatId: Long?) {
        val text = """
            ✅ <b>Ваш профиль одобрен!</b>

            Профиль прошёл проверку и теперь виден клиентам. Можно принимать записи.

            ${cta("Открыть профиль", deepLinkBuilder.masterProfileHome())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Notified master (chatId={}) about profile approval", masterChatId)
    }

    fun notifyMasterProfileRejected(masterChatId: Long?, reason: String) {
        val text = """
            ⚠️ <b>Профиль не прошёл проверку</b>

            Причина: ${e(reason)}

            Исправьте профиль и сохраните — он снова уйдёт на проверку.

            ${cta("Исправить профиль", deepLinkBuilder.masterProfileEdit())} · ${cta("Поддержка", deepLinkBuilder.masterHelp())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Notified master (chatId={}) about profile rejection", masterChatId)
    }

    fun notifyMasterProfileBlocked(masterChatId: Long?, reason: String) {
        val text = """
            ⛔️ <b>Профиль заблокирован</b>

            Причина: ${e(reason)}

            Будущие записи отменены. Если вы считаете, что это ошибка — свяжитесь с поддержкой.

            ${cta("Связаться с поддержкой", deepLinkBuilder.masterHelp())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Notified master (chatId={}) about profile block", masterChatId)
    }

    fun notifyMasterProfileUnblocked(masterChatId: Long?) {
        val text = """
            ✅ <b>Профиль разблокирован</b>

            Профиль снова виден клиентам — можно принимать записи. Ранее отменённые записи не восстановлены, при необходимости создайте их заново.

            ${cta("Открыть профиль", deepLinkBuilder.masterProfileHome())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Notified master (chatId={}) about profile unblock", masterChatId)
    }

    /** Profile PAUSED (soft hide by admin, reason shown). Existing bookings survive; no new ones. */
    fun notifyMasterProfilePaused(masterChatId: Long?, reason: String) {
        val text = """
            ⏸ <b>Профиль скрыт из каталога</b>

            Причина: ${e(reason)}

            Пока действует пауза, новые клиенты не видят профиль и не могут записаться. Уже существующие записи сохранены. Если вы считаете, что это ошибка — свяжитесь с поддержкой.

            ${cta("Связаться с поддержкой", deepLinkBuilder.masterHelp())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Notified master (chatId={}) about profile pause", masterChatId)
    }

    /** Profile UNPAUSED (admin reverted a soft hide) — back in the catalog. */
    fun notifyMasterProfileUnpaused(masterChatId: Long?) {
        val text = """
            ✅ <b>Профиль снова в каталоге</b>

            Пауза снята — профиль снова виден клиентам, можно принимать записи.

            ${cta("Открыть профиль", deepLinkBuilder.masterProfileHome())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Notified master (chatId={}) about profile unpause", masterChatId)
    }

    /** Account frozen (status → SUSPENDED): profile hidden, no new bookings, reversible. */
    fun notifyMasterProfileSuspended(masterChatId: Long?, reason: String) {
        val text = """
            🚫 <b>Ваш профиль временно заморожен</b>

            Причина: ${e(reason)}

            Пока действует заморозка, клиенты не видят профиль и не могут записаться. Это обратимо — после снятия ограничения профиль вернётся.

            ${cta("Связаться с поддержкой", deepLinkBuilder.masterHelp())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Notified master (chatId={}) about suspension", masterChatId)
    }

    /** Account banned (status → BANNED): access blocked. NOT framed as a reversible freeze. */
    fun notifyMasterProfileBanned(masterChatId: Long?, reason: String) {
        val text = """
            ⛔️ <b>Доступ к аккаунту заблокирован</b>

            Причина: ${e(reason)}

            Профиль скрыт, вход и приём записей недоступны. Если вы считаете, что это ошибка — свяжитесь с поддержкой.

            ${cta("Связаться с поддержкой", deepLinkBuilder.masterHelp())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Notified master (chatId={}) about ban", masterChatId)
    }

    /** Account restored (status → ACTIVE after a freeze/ban). */
    fun notifyMasterProfileReactivated(masterChatId: Long?) {
        val text = """
            ✅ <b>Доступ восстановлен</b>

            Ограничение снято — профиль снова виден клиентам, можно принимать записи.

            ${cta("Открыть профиль", deepLinkBuilder.masterProfileHome())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Notified master (chatId={}) about reactivation", masterChatId)
    }

    /** Admin removed the master's avatar (with a reason shown to the master). */
    fun notifyMasterAvatarRemoved(masterChatId: Long?, reason: String) {
        val text = """
            🖼️ <b>Аватар удалён модератором</b>

            Причина: ${e(reason)}

            Загрузите новое фото, соответствующее правилам, в редакторе профиля.

            ${cta("Обновить фото", deepLinkBuilder.masterProfileEdit())} · ${cta("Поддержка", deepLinkBuilder.masterHelp())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Notified master (chatId={}) about avatar removal", masterChatId)
    }

    /** Admin removed one of the master's portfolio photos (with a reason). */
    fun notifyMasterPortfolioPhotoRemoved(masterChatId: Long?, reason: String) {
        val text = """
            🖼️ <b>Фото из портфолио удалено модератором</b>

            Причина: ${e(reason)}

            Вы можете добавить другие фото, соответствующие правилам, в редакторе профиля.

            ${cta("Открыть портфолио", deepLinkBuilder.masterProfileEdit())} · ${cta("Поддержка", deepLinkBuilder.masterHelp())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Notified master (chatId={}) about portfolio photo removal", masterChatId)
    }

    /** Nudge the master to confirm an unverified contact (email/phone). */
    fun notifyMasterVerifyIdentity(masterChatId: Long?, channelLabel: String) {
        val text = """
            📨 <b>Подтвердите ${e(channelLabel)}</b>

            Чтобы не потерять доступ к записям и уведомлениям, подтвердите ${e(channelLabel)} в профиле.

            ${cta("Подтвердить сейчас", deepLinkBuilder.masterProfileEdit())}
        """.trimIndent()
        sendToMaster(masterChatId, text)
        log.debug("Nudged master (chatId={}) to verify {}", masterChatId, channelLabel)
    }

    /**
     * Telegram HTML anchor — renders as a tappable link. The URL is a trusted internal
     * deep-link from [deepLinkBuilder] (validated AppUrlProperties + literal paths), so it
     * is NOT entity-escaped — escaping `&` would corrupt query separators in the href. Only
     * the visible [label] is escaped.
     */
    private fun cta(label: String, url: String): String = "<a href=\"$url\">${e(label)}</a>"

    private fun sendToMaster(chatId: Long?, text: String) {
        if (chatId == null) return
        if (!masterBot.isConfigured) {
            log.warn("tg_notify_skipped: master bot not configured (masterChatId={})", chatId)
            return
        }
        masterBot.sendMessage(chatId, text)
    }

    private fun sendToClient(chatId: Long?, text: String) {
        if (chatId == null) return
        if (!clientBot.isConfigured) {
            log.warn("tg_notify_skipped: client bot not configured (clientChatId={})", chatId)
            return
        }
        clientBot.sendMessage(chatId, text)
    }

    private fun sendToMasterWithLink(chatId: Long?, text: String, bookingId: UUID?) {
        if (chatId == null) return
        if (!masterBot.isConfigured) {
            log.warn("tg_notify_skipped: master bot not configured (masterChatId={})", chatId)
            return
        }
        if (bookingId != null) {
            val url = deepLinkBuilder.bookingNotificationLink(RecipientRole.MASTER, bookingId)
            masterBot.sendMessageWithWebAppButton(chatId, text, "Открыть запись", url)
        } else {
            log.debug("tg_no_deep_link: bookingId=null, sending plain text to master")
            masterBot.sendMessage(chatId, text)
        }
    }

    private fun sendToClientWithLink(chatId: Long?, text: String, bookingId: UUID?) {
        if (chatId == null) return
        if (!clientBot.isConfigured) {
            log.warn("tg_notify_skipped: client bot not configured (clientChatId={})", chatId)
            return
        }
        if (bookingId != null) {
            val url = deepLinkBuilder.bookingNotificationLink(RecipientRole.CLIENT, bookingId)
            clientBot.sendMessageWithWebAppButton(chatId, text, "Открыть запись", url)
        } else {
            log.debug("tg_no_deep_link: bookingId=null, sending plain text to client")
            clientBot.sendMessage(chatId, text)
        }
    }
}
