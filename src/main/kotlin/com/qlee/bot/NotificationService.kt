package com.qlee.bot

import com.qlee.bookings.entity.Booking
import com.qlee.bookings.enums.CancelledBy
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Service
class NotificationService(
    private val telegramBotClient: TelegramBotClient,
) {
    private val log = LoggerFactory.getLogger(NotificationService::class.java)
    private val dateFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneOffset.UTC)

    fun notifyMasterNewBooking(booking: Booking) {
        val chatId = booking.master.user.telegramChatId ?: return
        val text = """
            📅 <b>Новая запись!</b>

            Услуга: ${booking.service.name}
            Время: ${dateFormatter.format(booking.startsAt)}

            Подтвердите или отмените запись в приложении.
        """.trimIndent()
        telegramBotClient.sendMessage(chatId, text)
        log.debug("Notified master (chatId={}) about new booking id={}", chatId, booking.id)
    }

    fun notifyClientBookingConfirmed(booking: Booking) {
        val chatId = booking.client.telegramChatId ?: return
        val text = """
            ✅ <b>Запись подтверждена!</b>

            Мастер: ${booking.master.displayName}
            Услуга: ${booking.service.name}
            Время: ${dateFormatter.format(booking.startsAt)}

            Ждём вас!
        """.trimIndent()
        telegramBotClient.sendMessage(chatId, text)
        log.debug("Notified client (chatId={}) about confirmed booking id={}", chatId, booking.id)
    }

    fun notifyBookingCancelled(booking: Booking, cancelledBy: CancelledBy) {
        val reason = booking.cancelReason?.let { " Причина: $it" } ?: ""

        when (cancelledBy) {
            CancelledBy.CLIENT -> {
                val masterChatId = booking.master.user.telegramChatId ?: return
                val text = """
                    ❌ <b>Запись отменена клиентом.</b>

                    Услуга: ${booking.service.name}
                    Время: ${dateFormatter.format(booking.startsAt)}$reason
                """.trimIndent()
                telegramBotClient.sendMessage(masterChatId, text)
            }
            CancelledBy.MASTER -> {
                val clientChatId = booking.client.telegramChatId ?: return
                val text = """
                    ❌ <b>Запись отменена мастером.</b>

                    Мастер: ${booking.master.displayName}
                    Услуга: ${booking.service.name}
                    Время: ${dateFormatter.format(booking.startsAt)}$reason
                """.trimIndent()
                telegramBotClient.sendMessage(clientChatId, text)
            }
            CancelledBy.SYSTEM -> {
                booking.client.telegramChatId?.let { chatId ->
                    telegramBotClient.sendMessage(chatId, "❌ Ваша запись на ${dateFormatter.format(booking.startsAt)} была отменена системой.")
                }
            }
        }
        log.debug("Notified about cancellation of booking id={}", booking.id)
    }

    fun notifyReminder(booking: Booking, hoursAhead: Int) {
        val timeLabel = if (hoursAhead == 1) "1 час" else "$hoursAhead часов"
        val text = """
            ⏰ <b>Напоминание!</b> Через $timeLabel у вас запись.

            Мастер: ${booking.master.displayName}
            Услуга: ${booking.service.name}
            Время: ${dateFormatter.format(booking.startsAt)}
        """.trimIndent()

        booking.client.telegramChatId?.let { telegramBotClient.sendMessage(it, text) }
        booking.master.user.telegramChatId?.let { telegramBotClient.sendMessage(it, text) }
        log.debug("Sent {}h reminder for booking id={}", hoursAhead, booking.id)
    }
}
