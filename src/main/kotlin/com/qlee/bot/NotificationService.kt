package com.qlee.bot

import com.qlee.bot.dto.BookingNotificationData
import com.qlee.bookings.enums.CancelledBy
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Service
class NotificationService(
    private val telegramBotClient: TelegramBotClient,
) {
    private val log = LoggerFactory.getLogger(NotificationService::class.java)
    private val dateFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneOffset.UTC)

    /**
     * Уведомить мастера о новой записи.
     * @Async: выполняется на virtual thread после возврата из BookingService,
     * не блокируя ответ клиенту.
     */
    @Async
    fun notifyMasterNewBooking(data: BookingNotificationData) {
        val chatId = data.masterChatId ?: return
        val text = """
            📅 <b>Новая запись!</b>

            Услуга: ${data.serviceName}
            Время: ${dateFormatter.format(data.startsAt)}

            Подтвердите или отмените запись в приложении.
        """.trimIndent()
        telegramBotClient.sendMessage(chatId, text)
        log.debug("Notified master (chatId={}) about new booking", chatId)
    }

    /**
     * Уведомить клиента о подтверждении записи.
     */
    @Async
    fun notifyClientBookingConfirmed(data: BookingNotificationData) {
        val chatId = data.clientChatId ?: return
        val text = """
            ✅ <b>Запись подтверждена!</b>

            Мастер: ${data.masterDisplayName}
            Услуга: ${data.serviceName}
            Время: ${dateFormatter.format(data.startsAt)}

            Ждём вас!
        """.trimIndent()
        telegramBotClient.sendMessage(chatId, text)
        log.debug("Notified client (chatId={}) about confirmed booking", chatId)
    }

    /**
     * Уведомить об отмене записи.
     */
    @Async
    fun notifyBookingCancelled(data: BookingNotificationData) {
        val reason = data.cancelReason?.let { " Причина: $it" } ?: ""

        when (data.cancelledBy) {
            CancelledBy.CLIENT -> {
                val masterChatId = data.masterChatId ?: return
                val lateLabel = if (data.isLateCancellation) "\n⚠️ <i>Поздняя отмена</i>" else ""
                val text = """
                    ❌ <b>Запись отменена клиентом.</b>

                    Услуга: ${data.serviceName}
                    Время: ${dateFormatter.format(data.startsAt)}$reason$lateLabel
                """.trimIndent()
                telegramBotClient.sendMessage(masterChatId, text)
            }
            CancelledBy.MASTER -> {
                val clientChatId = data.clientChatId ?: return
                val text = """
                    ❌ <b>Запись отменена мастером.</b>

                    Мастер: ${data.masterDisplayName}
                    Услуга: ${data.serviceName}
                    Время: ${dateFormatter.format(data.startsAt)}$reason
                """.trimIndent()
                telegramBotClient.sendMessage(clientChatId, text)
            }
            CancelledBy.SYSTEM -> {
                data.clientChatId?.let { chatId ->
                    telegramBotClient.sendMessage(
                        chatId,
                        "❌ Ваша запись на ${dateFormatter.format(data.startsAt)} была отменена системой."
                    )
                }
            }
            null -> return
        }
        log.debug("Notified about cancellation")
    }

    /**
     * Уведомить мастера об автоматической неявке клиента.
     */
    @Async
    fun notifyAutoNoShow(data: BookingNotificationData) {
        val chatId = data.masterChatId ?: return
        val text = """
            ⚠️ <b>Неявка клиента</b>

            Услуга: ${data.serviceName}
            Время: ${dateFormatter.format(data.startsAt)}

            Запись автоматически отмечена как неявка.
        """.trimIndent()
        telegramBotClient.sendMessage(chatId, text)
        log.debug("Notified master (chatId={}) about auto no-show", chatId)
    }

    /**
     * Напоминание за hoursAhead часов до записи.
     */
    @Async
    fun notifyReminder(data: BookingNotificationData, hoursAhead: Int) {
        val timeLabel = if (hoursAhead == 1) "1 час" else "$hoursAhead часов"
        val text = """
            ⏰ <b>Напоминание!</b> Через $timeLabel у вас запись.

            Мастер: ${data.masterDisplayName}
            Услуга: ${data.serviceName}
            Время: ${dateFormatter.format(data.startsAt)}
        """.trimIndent()

        data.clientChatId?.let { telegramBotClient.sendMessage(it, text) }
        data.masterChatId?.let { telegramBotClient.sendMessage(it, text) }
        log.debug("Sent {}h reminder", hoursAhead)
    }
}
