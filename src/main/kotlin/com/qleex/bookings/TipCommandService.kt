package com.qleex.bookings

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.payments.PaymentCreationService
import com.qleex.payments.PaymentsFeatureFlag
import com.qleex.payments.TipOptions
import com.qleex.payments.dto.CreateTipDto
import com.qleex.payments.dto.TipResultDto
import com.qleex.payments.enums.PaymentStatus
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class TipCommandService(
    private val bookingRepository: BookingRepository,
    private val paymentCreationService: PaymentCreationService,
    private val paymentsFlag: PaymentsFeatureFlag,
    private val auditService: AuditService,
    private val objectMapper: tools.jackson.databind.ObjectMapper,
    private val clock: Clock,
) {
    companion object {
        const val TIP_MIN_RUBLES = 50
        const val TIP_MAX_RUBLES = 10_000
        const val TIP_WINDOW_DAYS = 30L
    }

    @Transactional
    fun tipBooking(user: User, bookingId: UUID, dto: CreateTipDto): TipResultDto {
        paymentsFlag.require("Чаевые временно недоступны")
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.client.id != user.id) throw NotFoundException("Запись не найдена")
        if (booking.status != BookingStatus.COMPLETED)
            throw BusinessRuleException("Чаевые доступны только для завершённых записей")

        val tipDeadline = booking.endsAt.plus(TIP_WINDOW_DAYS, ChronoUnit.DAYS)
        if (Instant.now(clock).isAfter(tipDeadline))
            throw BusinessRuleException("Время для чаевых истекло")

        val amount = dto.amountRubles ?: throw BusinessRuleException("Укажите сумму чаевых")
        // B6 — Long throughout so absurdly priced services don't wrap Int and
        // turn maxTip negative (`minOf(10_000, -X) = -X` would silently let any
        // positive amount through the imperative gate; the @field:Max(10_000)
        // DTO check is the only remaining defence). servicePriceSnapshotKopecks
        // is BIGINT in the schema (V21), so the division stays in Long domain.
        val bookingPriceRubles: Long = booking.servicePriceSnapshotKopecks / 100
        val maxTip: Long = minOf(TIP_MAX_RUBLES.toLong(), bookingPriceRubles)
        if (amount < TIP_MIN_RUBLES)
            throw BusinessRuleException("Минимальные чаевые — $TIP_MIN_RUBLES₽")
        if (amount.toLong() > maxTip)
            throw BusinessRuleException("Максимальные чаевые — $maxTip₽")

        val amountKopecks = amount.toLong() * 100L
        val tipOptions = TipOptions(
            savedPaymentMethodId = dto.savedPaymentMethodId,
            deviceId = dto.deviceId,
            userId = user.id,
        )
        val result = paymentCreationService.initiateTip(booking, amountKopecks, tipOptions)

        auditService.log(
            "TIP_CREATED", user.id, "BOOKING", bookingId.toString(),
            objectMapper.writeValueAsString(
                mapOf("amountKopecks" to amountKopecks, "bookingPriceKopecks" to booking.servicePriceSnapshotKopecks),
            ),
        )

        return TipResultDto(
            paymentId = result.paymentId,
            confirmationUrl = result.confirmationUrl,
            status = PaymentStatus.PENDING,
            amountRubles = amount.toLong(),
        )
    }
}
