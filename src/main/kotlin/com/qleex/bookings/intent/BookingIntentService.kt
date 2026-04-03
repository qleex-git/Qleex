package com.qleex.bookings.intent

import com.qleex.bookings.intent.dto.CreateBookingIntentDto
import com.qleex.bookings.intent.entity.BookingIntent
import com.qleex.bookings.intent.enums.BookingIntentStatus
import com.qleex.bookings.intent.repository.BookingIntentRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

@Service
class BookingIntentService(
    private val intentRepository: BookingIntentRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val clock: Clock,
) {
    companion object {
        val OPEN_STATUSES = listOf(BookingIntentStatus.ACTIVE, BookingIntentStatus.NOTIFIED)
        val MIN_ADVANCE: Duration = Duration.ofMinutes(30)
    }

    @Transactional
    fun recordIntent(client: User, dto: CreateBookingIntentDto): BookingIntent {
        val now = Instant.now(clock)
        if (dto.desiredStart.isBefore(now.plus(MIN_ADVANCE)))
            throw BusinessRuleException("Слишком близкое время")

        val master = masterProfileRepository.findById(dto.masterId)
            .orElseThrow { NotFoundException("Мастер не найден") }
        val service = masterServiceRepository.findByIdAndMasterId(dto.serviceId, master.id!!)
            ?: throw NotFoundException("Услуга не найдена")

        // Find existing open intent for same choice
        val existing = intentRepository.findOpenByClientAndChoice(
            client.id!!, dto.masterId, dto.serviceId, dto.desiredStart, OPEN_STATUSES,
        )
        if (existing != null) {
            existing.updatedAt = now
            return intentRepository.save(existing)
        }

        return intentRepository.save(
            BookingIntent(
                client = client, master = master, service = service,
                variantId = dto.variantId, desiredStart = dto.desiredStart,
            )
        )
    }

    @Transactional
    fun dismissIntent(client: User, intentId: UUID) {
        val intent = intentRepository.findById(intentId)
            .orElseThrow { NotFoundException("Намерение не найдено") }
        if (intent.client.id != client.id) throw NotFoundException("Намерение не найдено")
        if (intent.status !in OPEN_STATUSES) return // idempotent
        intent.status = BookingIntentStatus.DISMISSED
        intent.dismissedAt = Instant.now(clock)
        intentRepository.save(intent)
    }

    @Transactional
    fun convertFromBooking(clientId: UUID, masterId: UUID, serviceId: UUID, desiredStart: Instant, bookingId: UUID) {
        val intent = intentRepository.findForConversion(clientId, masterId, serviceId, desiredStart, OPEN_STATUSES)
            ?: return // no matching intent, OK
        if (intent.status == BookingIntentStatus.CONVERTED && intent.convertedBookingId == bookingId) return // idempotent
        intent.status = BookingIntentStatus.CONVERTED
        intent.convertedAt = Instant.now(clock)
        intent.convertedBookingId = bookingId
        intentRepository.save(intent)
    }

    @Transactional
    fun claimForNotification(intent: BookingIntent): Boolean {
        if (intent.status != BookingIntentStatus.ACTIVE) return false
        intent.status = BookingIntentStatus.NOTIFIED
        intent.notifiedAt = Instant.now(clock)
        intent.notificationAttempts += 1
        intentRepository.save(intent)
        return true
    }

    @Transactional
    fun expireBatch(intents: List<BookingIntent>) {
        val now = Instant.now(clock)
        for (i in intents) {
            if (i.status !in OPEN_STATUSES) continue
            i.status = BookingIntentStatus.EXPIRED
            i.updatedAt = now
        }
        intentRepository.saveAll(intents)
    }
}
