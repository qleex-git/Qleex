package com.qleex.bot

import com.qleex.bot.dto.BookingNotificationData
import com.qleex.bookings.enums.CancelledBy
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.payments.PaymentDisplayFormatter
import com.qleex.payments.PaymentDisplayFormatter.PaymentLineContext
import com.qleex.payments.dto.TipEventData
import com.qleex.reviews.dto.ReviewReplyEventData
import com.qleex.users.entity.User
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Service
class NotificationService(
    @Qualifier("clientBotClient") private val clientBot: TelegramBotClient,
    @Qualifier("masterBotClient") private val masterBot: TelegramBotClient,
) {
    private val log = LoggerFactory.getLogger(NotificationService::class.java)
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")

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

    fun notifyMasterNewBooking(data: BookingNotificationData) {
        val text = """
            <b>Новая запись!</b>

            Услуга: ${data.serviceName}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data)}

            Подтвердите или отмените запись в приложении.
        """.trimIndent()
        sendToMaster(data.masterChatId, text)
        log.debug("Notified master (chatId={}) about new booking", data.masterChatId)
    }

    fun notifyClientBookingConfirmed(data: BookingNotificationData) {
        val text = """
            <b>Запись подтверждена!</b>

            Мастер: ${data.masterDisplayName}
            Услуга: ${data.serviceName}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data)}

            Ждём вас!
        """.trimIndent()
        sendToClient(data.clientChatId, text)
        log.debug("Notified client (chatId={}) about confirmed booking", data.clientChatId)
    }

    fun notifyBookingCancelled(data: BookingNotificationData) {
        val reason = data.cancelReason?.let { " Причина: $it" } ?: ""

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

                    Услуга: ${data.serviceName}
                    Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data, paymentContext)}$reason$lateLabel
                """.trimIndent()
                sendToMaster(masterChatId, text)
            }
            CancelledBy.MASTER -> {
                val clientChatId = data.clientChatId ?: return
                val text = """
                    <b>Запись отменена мастером.</b>

                    Мастер: ${data.masterDisplayName}
                    Услуга: ${data.serviceName}
                    Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data, PaymentLineContext.POST_VISIT)}$reason
                """.trimIndent()
                sendToClient(clientChatId, text)
            }
            CancelledBy.SYSTEM -> {
                data.clientChatId?.let { chatId ->
                    sendToClient(
                        chatId,
                        "Ваша запись на ${formatDateTime(data.startsAt, data.masterTimezone)} была отменена системой."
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

            Мастер: ${data.masterDisplayName}
            Услуга: ${data.serviceName}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data, PaymentLineContext.POST_VISIT)}

            Откройте приложение, чтобы оценить визит
        """.trimIndent()
        sendToClient(data.clientChatId, text)
        log.debug("Notified client (chatId={}) about completed booking", data.clientChatId)
    }

    fun notifyMasterBookingNoShow(data: BookingNotificationData) {
        val text = """
            <b>Неявка клиента</b>

            Услуга: ${data.serviceName}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data, PaymentLineContext.LATE_CANCEL_OR_NO_SHOW)}
        """.trimIndent()
        sendToMaster(data.masterChatId, text)
        log.debug("Notified master (chatId={}) about no-show", data.masterChatId)
    }

    fun notifyMasterArrivalReminder(data: BookingNotificationData) {
        val text = """
            <b>Клиент ещё не отмечен!</b>

            Услуга: ${data.serviceName}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}

            Отметьте приход клиента в приложении.
        """.trimIndent()
        sendToMaster(data.masterChatId, text)
        log.debug("Sent arrival reminder to master (chatId={})", data.masterChatId)
    }

    fun notifyMasterCompleteReminder(data: BookingNotificationData) {
        val text = """
            <b>Завершите визит!</b>

            Услуга: ${data.serviceName}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}

            Не забудьте завершить визит в приложении.
        """.trimIndent()
        sendToMaster(data.masterChatId, text)
        log.debug("Sent complete reminder to master (chatId={})", data.masterChatId)
    }

    fun notifyAutoNoShow(data: BookingNotificationData) {
        val text = """
            <b>Неявка клиента</b>

            Услуга: ${data.serviceName}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data, PaymentLineContext.LATE_CANCEL_OR_NO_SHOW)}

            Запись автоматически отмечена как неявка.
        """.trimIndent()
        sendToMaster(data.masterChatId, text)
        log.debug("Notified master (chatId={}) about auto no-show", data.masterChatId)
    }

    fun notifyReminder(data: BookingNotificationData, hoursAhead: Int) {
        val timeLabel = if (hoursAhead == 1) "1 час" else "$hoursAhead часов"
        val text = """
            <b>Напоминание!</b> Через $timeLabel у вас запись.

            Мастер: ${data.masterDisplayName}
            Услуга: ${data.serviceName}
            Время: ${formatDateTime(data.startsAt, data.masterTimezone)}${paymentLine(data)}
        """.trimIndent()

        sendToClient(data.clientChatId, text)
        sendToMaster(data.masterChatId, text)
        log.debug("Sent {}h reminder", hoursAhead)
    }

    fun notifyClientReviewReply(data: ReviewReplyEventData) {
        val text = """
            <b>Ответ на ваш отзыв</b>

            Мастер ${data.masterDisplayName} ответил на ваш отзыв за услугу "${data.serviceName}".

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

        val masterText = """
            <b>Запись перенесена</b>

            Услуга: ${data.serviceName}
            Было: $oldTime
            Стало: $newTime$payment
        """.trimIndent()
        sendToMaster(data.masterChatId, masterText)

        val clientText = """
            <b>Запись перенесена ✓</b>

            ${data.serviceName} у ${data.masterDisplayName}
            Новое время: $newTime$payment
        """.trimIndent()
        sendToClient(data.clientChatId, clientText)
        log.debug("Notified about reschedule (old={}, new={})", data.oldBookingId, data.newBookingId)
    }

    fun notifyMasterTipReceived(data: TipEventData) {
        val text = """
            <b>Получены чаевые!</b>

            Вам оставили ${data.amountRubles}₽ за "${data.serviceName}".

            Спасибо за отличную работу!
        """.trimIndent()
        sendToMaster(data.masterChatId, text)
        log.debug("Notified master (chatId={}) about tip received", data.masterChatId)
    }

    fun sendAccountDeletionWarning(user: User) {
        val text = "⚠️ Запрошено удаление вашего аккаунта Qleex через 30 дней. " +
            "Если это не вы — немедленно свяжитесь с поддержкой."
        sendToClient(user.telegramClientChatId, text)
        sendToMaster(user.telegramMasterChatId, text)
        log.debug("Sent account deletion warning to user {}", user.id)
    }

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
}
