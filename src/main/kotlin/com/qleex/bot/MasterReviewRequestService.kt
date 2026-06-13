package com.qleex.bot

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.bot.dto.toNotificationData
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.notifications.dispatch.NotificationDispatchService
import com.qleex.notifications.enums.NotificationChannel
import com.qleex.notifications.enums.NotificationType
import com.qleex.reviews.dto.ReviewRequestResultDto
import com.qleex.reviews.repository.ReviewRepository
import com.qleex.users.entity.User
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Master-initiated "Запросить отзыв" — the on-demand counterpart to the automatic
 * [ReviewRequestScheduler]. The master taps a button on a completed booking and we fire
 * the SAME Telegram "how was your visit?" prompt immediately, reusing the scheduler's
 * dispatch decision + [ReviewRequestPublisher] idempotency marker.
 *
 * Guards: ownership, COMPLETED only, no existing review, client has a Telegram chat, and a
 * 24h cooldown (manual or auto) so a client is never spammed. Respects the client's
 * notification consent/quiet-hours via [NotificationDispatchService] — on quiet hours we
 * leave the booking unmarked so the scheduler delivers it later (QUEUED).
 */
@Service
class MasterReviewRequestService(
    private val bookingRepository: BookingRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val reviewRepository: ReviewRepository,
    private val dispatchService: NotificationDispatchService,
    private val notificationService: NotificationService,
    private val publisher: ReviewRequestPublisher,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    companion object {
        // Don't let a master re-ping the same client more than once a day (covers the auto
        // nudge too, since both stamp review_request_sent_at).
        val COOLDOWN: Duration = Duration.ofHours(24)
    }

    @Transactional
    fun requestReview(master: User, bookingId: UUID): ReviewRequestResultDto {
        val masterProfile = masterProfileRepository.findByUserId(master.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        // Ownership — don't leak existence of other masters' bookings.
        if (booking.master.id != masterProfile.id) throw NotFoundException("Запись не найдена")
        if (booking.status != BookingStatus.COMPLETED) {
            throw BusinessRuleException("Отзыв можно запросить только по завершённой записи")
        }
        if (reviewRepository.existsByBookingId(bookingId)) {
            throw BusinessRuleException("Клиент уже оставил отзыв")
        }
        val client = booking.client
        if (client.telegramClientChatId == null) {
            throw BusinessRuleException("Клиент не подключил Telegram — запрос не отправить")
        }
        val now = Instant.now(clock)
        booking.reviewRequestSentAt?.let { sentAt ->
            if (Duration.between(sentAt, now) < COOLDOWN) {
                throw BusinessRuleException("Запрос уже отправлен недавно — попробуйте позже")
            }
        }
        val clientId = client.id ?: throw NotFoundException("Запись не найдена")

        return when (dispatchService.shouldDispatch(clientId, NotificationType.REVIEW_REQUEST, NotificationChannel.TELEGRAM)) {
            NotificationDispatchService.Decision.SEND -> {
                // Mark BEFORE send (at-most-once), mirroring the scheduler.
                publisher.markHandled(bookingId, now)
                notificationService.notifyClientReviewRequest(booking.toNotificationData())
                meterRegistry.counter("review_request.manual_sent").increment()
                ReviewRequestResultDto("SENT", "Запрос на отзыв отправлен клиенту")
            }
            NotificationDispatchService.Decision.DROP_CHANNEL_OFF,
            NotificationDispatchService.Decision.DROP_CATEGORY_OPT_OUT ->
                throw BusinessRuleException("Клиент отключил уведомления — запрос не отправить")
            NotificationDispatchService.Decision.DROP_QUIET_HOURS -> {
                // Leave review_request_sent_at NULL → the scheduler delivers after quiet hours.
                meterRegistry.counter("review_request.manual_queued").increment()
                ReviewRequestResultDto("QUEUED", "У клиента сейчас тихие часы — отправим автоматически чуть позже")
            }
        }
    }
}
