package com.qleex.notifications.content

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.RescheduleEventData
import com.qleex.payments.PaymentDisplayFormatter
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Service
class NotificationContentBuilder {

    private val log = LoggerFactory.getLogger(NotificationContentBuilder::class.java)

    data class EmailContent(val subject: String, val htmlBody: String, val plainBody: String)
    data class SmsContent(val text: String)
    enum class RecipientRole { CLIENT, MASTER }

    fun buildEmail(type: DomainEventType, data: BookingNotificationData, role: RecipientRole, cta: DeepLinkBuilder.EmailCta? = null): EmailContent? {
        val tz = data.masterTimezone
        val time = formatDateTime(data.startsAt, tz)
        val price = PaymentDisplayFormatter.formatRub(data.priceKopecks)

        val (subject, bodyHtml, bodyPlain) = when (type) {
            DomainEventType.BOOKING_CREATED -> {
                Triple(
                    "Новая запись — Qleex",
                    "Новая запись на <b>${escapeHtml(data.serviceName)}</b><br>Дата: $time<br>Стоимость: $price",
                    "Новая запись на ${data.serviceName}\nДата: $time\nСтоимость: $price",
                )
            }
            DomainEventType.BOOKING_CONFIRMED -> {
                Triple(
                    "Запись подтверждена — Qleex",
                    "Запись на <b>${escapeHtml(data.serviceName)}</b> подтверждена<br>Мастер: ${escapeHtml(data.masterDisplayName)}<br>Дата: $time<br>Стоимость: $price",
                    "Запись на ${data.serviceName} подтверждена\nМастер: ${data.masterDisplayName}\nДата: $time\nСтоимость: $price",
                )
            }
            DomainEventType.BOOKING_CANCELLED -> {
                val cancelInfo = when (data.cancelledBy) {
                    CancelledBy.CLIENT -> "клиентом"
                    CancelledBy.MASTER -> "мастером"
                    CancelledBy.SYSTEM -> "системой"
                    null -> ""
                }
                val reason = data.cancelReason?.let { "<br>Причина: ${escapeHtml(it)}" } ?: ""
                val reasonPlain = data.cancelReason?.let { "\nПричина: $it" } ?: ""
                Triple(
                    "Запись отменена — Qleex",
                    "Запись на <b>${escapeHtml(data.serviceName)}</b> отменена $cancelInfo<br>Дата: $time$reason",
                    "Запись на ${data.serviceName} отменена $cancelInfo\nДата: $time$reasonPlain",
                )
            }
            DomainEventType.BOOKING_COMPLETED, DomainEventType.AUTO_COMPLETED -> {
                Triple(
                    "Визит завершён — Qleex",
                    "Визит завершён: <b>${escapeHtml(data.serviceName)}</b><br>Мастер: ${escapeHtml(data.masterDisplayName)}<br>Стоимость: $price",
                    "Визит завершён: ${data.serviceName}\nМастер: ${data.masterDisplayName}\nСтоимость: $price",
                )
            }
            DomainEventType.REVIEW_CREATED -> {
                Triple(
                    "Новый отзыв — Qleex",
                    "Клиент оставил отзыв за услугу <b>${escapeHtml(data.serviceName)}</b>.<br>Откройте приложение, чтобы ответить.",
                    "Клиент оставил отзыв за услугу ${data.serviceName}. Откройте приложение, чтобы ответить.",
                )
            }
            DomainEventType.BOOKING_RESCHEDULED -> return null // handled separately
            DomainEventType.REMINDER_24H -> {
                val subjectText = "Напоминание: запись завтра — Qleex"
                if (role == RecipientRole.CLIENT) {
                    Triple(
                        subjectText,
                        "Напоминание: завтра у вас запись на <b>${escapeHtml(data.serviceName)}</b><br>Мастер: ${escapeHtml(data.masterDisplayName)}<br>Время: $time",
                        "Напоминание: завтра у вас запись на ${data.serviceName}\nМастер: ${data.masterDisplayName}\nВремя: $time",
                    )
                } else {
                    Triple(
                        subjectText,
                        "Напоминание: завтра запись <b>${escapeHtml(data.serviceName)}</b><br>Время: $time",
                        "Напоминание: завтра запись ${data.serviceName}\nВремя: $time",
                    )
                }
            }
            DomainEventType.REMINDER_1H -> {
                val subjectText = "Запись через 1 час — Qleex"
                if (role == RecipientRole.CLIENT) {
                    Triple(
                        subjectText,
                        "Через 1 час: <b>${escapeHtml(data.serviceName)}</b> у ${escapeHtml(data.masterDisplayName)}",
                        "Через 1 час: ${data.serviceName} у ${data.masterDisplayName}",
                    )
                } else {
                    Triple(
                        subjectText,
                        "Через 1 час: <b>${escapeHtml(data.serviceName)}</b><br>Время: $time",
                        "Через 1 час: ${data.serviceName}\nВремя: $time",
                    )
                }
            }
            else -> return null
        }

        return EmailContent(
            subject = subject,
            htmlBody = wrapHtmlEmail(subject, bodyHtml, cta),
            plainBody = buildPlainText(subject, bodyPlain, cta),
        )
    }

    fun buildSms(type: DomainEventType, data: BookingNotificationData, role: RecipientRole): SmsContent? {
        val time = formatDateTime(data.startsAt, data.masterTimezone)

        val text = when (type) {
            DomainEventType.BOOKING_CONFIRMED -> {
                if (role == RecipientRole.CLIENT)
                    "Qleex: запись подтверждена. ${data.serviceName}, $time"
                else return null
            }
            DomainEventType.BOOKING_CANCELLED -> {
                val who = when (data.cancelledBy) {
                    CancelledBy.CLIENT -> "клиентом"
                    CancelledBy.MASTER -> "мастером"
                    CancelledBy.SYSTEM -> "системой"
                    null -> ""
                }
                "Qleex: запись отменена $who. ${data.serviceName}, $time"
            }
            DomainEventType.REMINDER_1H -> {
                if (role == RecipientRole.CLIENT)
                    "Qleex: через 1 час ${data.serviceName} у ${data.masterDisplayName}"
                else
                    "Qleex: через 1 час ${data.serviceName}, $time"
            }
            else -> return null
        }

        if (text.length > 160) {
            log.warn("SMS exceeds 160 chars ({} chars): eventType={}", text.length, type)
        }
        return SmsContent(text)
    }

    fun buildRescheduleEmail(data: RescheduleEventData, role: RecipientRole, cta: DeepLinkBuilder.EmailCta? = null): EmailContent {
        val tz = data.masterTimezone
        val oldTime = formatDateTime(data.oldStartsAt, tz)
        val newTime = formatDateTime(data.newStartsAt, tz)

        val bodyHtml: String
        val bodyPlain: String
        if (role == RecipientRole.CLIENT) {
            bodyHtml =
                "Запись на <b>${escapeHtml(data.serviceName)}</b> перенесена<br>Было: $oldTime<br>Стало: $newTime<br>Мастер: ${escapeHtml(data.masterDisplayName)}"
            bodyPlain = "Запись на ${data.serviceName} перенесена\nБыло: $oldTime\nСтало: $newTime\nМастер: ${data.masterDisplayName}"
        } else {
            bodyHtml = "Запись на <b>${escapeHtml(data.serviceName)}</b> перенесена<br>Было: $oldTime<br>Стало: $newTime"
            bodyPlain = "Запись на ${data.serviceName} перенесена\nБыло: $oldTime\nСтало: $newTime"
        }

        return EmailContent(
            subject = "Запись перенесена — Qleex",
            htmlBody = wrapHtmlEmail("Запись перенесена — Qleex", bodyHtml, cta),
            plainBody = buildPlainText("Запись перенесена — Qleex", bodyPlain, cta),
        )
    }

    fun buildRescheduleSms(data: RescheduleEventData, role: RecipientRole): SmsContent? {
        val newTime = formatDateTime(data.newStartsAt, data.masterTimezone)
        val text = "Qleex: запись перенесена на $newTime. ${data.serviceName}"
        if (text.length > 160) {
            log.warn("SMS exceeds 160 chars ({} chars): reschedule", text.length)
        }
        return SmsContent(text)
    }

    fun formatDateTime(instant: Instant, timezone: String): String {
        val zone = try {
            ZoneId.of(timezone)
        } catch (_: Exception) {
            ZoneId.of("UTC")
        }
        return instant.atZone(zone).format(DATE_TIME_FORMATTER)
    }

    fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    fun wrapHtmlEmail(subject: String, bodyHtml: String, cta: DeepLinkBuilder.EmailCta? = null): String {
        val ctaBlock = if (cta != null) """
          <div style="margin-top: 20px; text-align: center;">
            <a href="${cta.url}" style="display: inline-block; padding: 12px 24px; background: #111; color: #fff; border-radius: 12px; text-decoration: none; font-weight: 600; font-size: 15px;">${cta.label}</a>
          </div>
        """.trimIndent() else ""

        return """
        <!DOCTYPE html>
        <html><body style="font-family: -apple-system, sans-serif; max-width: 560px; margin: 0 auto; padding: 24px; color: #1a1a1a;">
          <div style="border-bottom: 2px solid #f0f0f0; padding-bottom: 16px; margin-bottom: 16px;">
            <b style="font-size: 18px;">Qleex</b>
          </div>
          <div>$bodyHtml</div>
          $ctaBlock
          <div style="border-top: 1px solid #f0f0f0; padding-top: 16px; margin-top: 24px; font-size: 13px; color: #999;">
            Вопросы? Напишите на <a href="mailto:support@qleex.com">support@qleex.com</a><br>
            Вы получаете это письмо, потому что зарегистрированы на Qleex.
          </div>
        </body></html>
            """.trimIndent()
    }

    private fun buildPlainText(subject: String, bodyText: String, cta: DeepLinkBuilder.EmailCta? = null): String {
        val ctaLine = if (cta != null) "\n\n${cta.label}: ${cta.url}" else ""
        return "$bodyText$ctaLine\n\n---\nВопросы? Напишите на support@qleex.com\nВы получаете это письмо, потому что зарегистрированы на Qleex."
    }

    companion object {
        private val DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
    }
}
