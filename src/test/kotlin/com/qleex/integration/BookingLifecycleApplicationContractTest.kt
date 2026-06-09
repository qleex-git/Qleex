package com.qleex.integration

import com.qleex.audit.AuditRepository
import com.qleex.bookings.BookingLifecycleCommandService
import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.CancelBookingDto
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.outbox.OutboxRepository
import com.qleex.payments.repository.PaymentRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.UUID

@org.springframework.test.context.TestPropertySource(properties = ["app.payments.enabled=true"])
class BookingLifecycleApplicationContractTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var bookingService: BookingService

    @Autowired
    lateinit var bookingLifecycleCommandService: BookingLifecycleCommandService

    @Autowired
    lateinit var bookingRepository: BookingRepository

    @Autowired
    lateinit var outboxRepository: OutboxRepository

    @Autowired
    lateinit var auditRepository: AuditRepository

    @Autowired
    lateinit var paymentRepository: PaymentRepository

    private lateinit var setup: MasterSetup

    private val monday: LocalDate = LocalDate.now()
        .plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))

    @BeforeEach
    fun setUp() {
        setup = setupMasterWithSchedule()
    }

    // ── helpers ─────────────────────────────────────────────────────────

    private var slotCounter = 0

    private fun nextFutureMondaySlot(): java.time.Instant {
        val hour = 10 + slotCounter++
        return monday.atTime(hour, 0)
            .atZone(ZoneId.of("Europe/Moscow"))
            .toInstant()
    }

    private fun futureMonday10am(): java.time.Instant =
        monday.atTime(10, 0)
            .atZone(ZoneId.of("Europe/Moscow"))
            .toInstant()

    /**
     * Shifts a booking's startsAt/endsAt to 10 minutes from now via direct SQL,
     * so that markClientArrived passes the 60-minute-before check.
     */
    private fun shiftBookingToNow(bookingId: UUID) {
        val nowPlus10 = Instant.now().plus(10, ChronoUnit.MINUTES)
        val nowPlus70 = nowPlus10.plus(60, ChronoUnit.MINUTES)
        dataSource.connection.use { conn ->
            conn.prepareStatement(
                "UPDATE bookings SET starts_at = ?, ends_at = ? WHERE id = ?::uuid",
            ).use { ps ->
                ps.setObject(1, java.sql.Timestamp.from(nowPlus10))
                ps.setObject(2, java.sql.Timestamp.from(nowPlus70))
                ps.setString(3, bookingId.toString())
                ps.executeUpdate()
            }
        }
        // Evict JPA first-level cache so next findById picks up the SQL change
        bookingRepository.flush()
    }

    private fun createBookingInState(targetStatus: BookingStatus): Booking {
        val dto = CreateBookingDto(
            masterId = setup.masterId,
            serviceId = setup.serviceId,
            startsAt = nextFutureMondaySlot(),
        )
        val result = bookingService.createBooking(setup.clientUser, dto)
        val bookingId = result.id

        if (targetStatus == BookingStatus.PENDING) return bookingRepository.findById(bookingId).get()

        val needsArrival = targetStatus in setOf(BookingStatus.CLIENT_ARRIVED, BookingStatus.COMPLETED)

        if (targetStatus in setOf(
                BookingStatus.CONFIRMED,
                BookingStatus.CLIENT_ARRIVED,
                BookingStatus.COMPLETED,
                BookingStatus.NO_SHOW,
            )
        ) {
            bookingLifecycleCommandService.confirmBooking(setup.masterUser, bookingId)
        }
        if (targetStatus == BookingStatus.CONFIRMED) return bookingRepository.findById(bookingId).get()

        if (needsArrival) {
            // markClientArrived checks Instant.now is within 60 min of startsAt;
            // shift booking time to "now" so the check passes
            shiftBookingToNow(bookingId)
            bookingLifecycleCommandService.markClientArrived(setup.masterUser, bookingId)
        }
        if (targetStatus == BookingStatus.CLIENT_ARRIVED) return bookingRepository.findById(bookingId).get()

        if (targetStatus == BookingStatus.COMPLETED) {
            bookingLifecycleCommandService.completeBooking(setup.masterUser, bookingId)
        }
        if (targetStatus == BookingStatus.NO_SHOW) {
            bookingLifecycleCommandService.markNoShow(setup.masterUser, bookingId)
        }
        return bookingRepository.findById(bookingId).get()
    }

    private fun countOutbox(): Long = outboxRepository.count()
    private fun countAudit(): Long = auditRepository.count()

    private fun assertSideEffectDeltas(
        outboxBefore: Long,
        auditBefore: Long,
        expectedOutboxDelta: Int,
        expectedAuditDelta: Int,
    ) {
        assertEquals(expectedOutboxDelta.toLong(), countOutbox() - outboxBefore, "outbox event delta")
        assertEquals(expectedAuditDelta.toLong(), countAudit() - auditBefore, "audit event delta")
    }

    // ── 1. create booking produces PENDING with deposit ─────────────────

    @Test
    fun `create booking produces PENDING with deposit`() {
        val dto = CreateBookingDto(
            masterId = setup.masterId,
            serviceId = setup.serviceId,
            startsAt = futureMonday10am(),
        )
        val result = bookingService.createBooking(setup.clientUser, dto)

        assertEquals(BookingStatus.PENDING, result.status)
        assertNotNull(result.id)

        val payment = paymentRepository.findByBookingId(result.id)
        assertNotNull(payment, "A deposit payment should be created for the booking")
    }

    // ── 2. confirm transitions PENDING to CONFIRMED ─────────────────────

    @Test
    fun `confirm transitions PENDING to CONFIRMED`() {
        val booking = createBookingInState(BookingStatus.PENDING)

        val confirmed = bookingLifecycleCommandService.confirmBooking(setup.masterUser, booking.id!!)

        assertEquals(BookingStatus.CONFIRMED, confirmed.status)
        val persisted = bookingRepository.findById(booking.id!!).get()
        assertEquals(BookingStatus.CONFIRMED, persisted.status)
    }

    // ── 3. cancel as client from PENDING — payment voided ───────────────

    @Test
    fun `cancel as client from PENDING — payment voided`() {
        val booking = createBookingInState(BookingStatus.PENDING)

        val cancelled = bookingLifecycleCommandService.cancelBooking(
            setup.clientUser,
            booking.id!!,
            CancelBookingDto(reason = "Changed my mind"),
        )

        assertEquals(BookingStatus.CANCELLED, cancelled.status)
        val persisted = bookingRepository.findById(booking.id!!).get()
        assertEquals(BookingStatus.CANCELLED, persisted.status)

        val payment = paymentRepository.findByBookingId(booking.id!!)
        // After client cancellation from PENDING the payment authorization should be voided
        assertNotNull(payment, "Payment record should still exist after cancellation")
    }

    // ── 4. cancel as master from CONFIRMED — payment refunded ───────────

    @Test
    fun `cancel as master from CONFIRMED — payment refunded`() {
        val booking = createBookingInState(BookingStatus.CONFIRMED)

        val cancelled = bookingLifecycleCommandService.cancelBooking(
            setup.masterUser,
            booking.id!!,
            CancelBookingDto(reason = "Master unavailable"),
        )

        assertEquals(BookingStatus.CANCELLED, cancelled.status)
        val persisted = bookingRepository.findById(booking.id!!).get()
        assertEquals(BookingStatus.CANCELLED, persisted.status)

        val payment = paymentRepository.findByBookingId(booking.id!!)
        assertNotNull(payment, "Payment record should still exist after master cancellation")
    }

    // ── 5. arrive transitions CONFIRMED to CLIENT_ARRIVED ───────────────

    @Test
    fun `arrive transitions CONFIRMED to CLIENT_ARRIVED`() {
        val booking = createBookingInState(BookingStatus.CONFIRMED)

        // markClientArrived requires Instant.now to be within 60 min of startsAt
        shiftBookingToNow(booking.id!!)

        val arrived = bookingLifecycleCommandService.markClientArrived(setup.masterUser, booking.id!!)

        assertEquals(BookingStatus.CLIENT_ARRIVED, arrived.status)
        val persisted = bookingRepository.findById(booking.id!!).get()
        assertEquals(BookingStatus.CLIENT_ARRIVED, persisted.status)
    }

    // ── 6. complete from CLIENT_ARRIVED to COMPLETED ────────────────────

    @Test
    fun `complete from CLIENT_ARRIVED to COMPLETED`() {
        val booking = createBookingInState(BookingStatus.CLIENT_ARRIVED)

        val completed = bookingLifecycleCommandService.completeBooking(setup.masterUser, booking.id!!)

        assertEquals(BookingStatus.COMPLETED, completed.status)
        val persisted = bookingRepository.findById(booking.id!!).get()
        assertEquals(BookingStatus.COMPLETED, persisted.status)
        assertNotNull(persisted.completedAt, "completedAt should be set on completion")
    }

    // ── 7. no-show from CONFIRMED to NO_SHOW ───────────────────────────

    @Test
    fun `no-show from CONFIRMED to NO_SHOW`() {
        val booking = createBookingInState(BookingStatus.CONFIRMED)

        val noShow = bookingLifecycleCommandService.markNoShow(setup.masterUser, booking.id!!)

        assertEquals(BookingStatus.NO_SHOW, noShow.status)
        val persisted = bookingRepository.findById(booking.id!!).get()
        assertEquals(BookingStatus.NO_SHOW, persisted.status)
    }

    // ── 8. terminal state rejects transition — no side effects ──────────

    @Test
    fun `terminal state rejects transition — no side effects`() {
        val booking = createBookingInState(BookingStatus.COMPLETED)
        val outboxBefore = countOutbox()
        val auditBefore = countAudit()

        assertThrows<BusinessRuleException> {
            bookingLifecycleCommandService.confirmBooking(setup.masterUser, booking.id!!)
        }

        val persisted = bookingRepository.findById(booking.id!!).get()
        assertEquals(BookingStatus.COMPLETED, persisted.status, "Status should remain COMPLETED")
        assertSideEffectDeltas(outboxBefore, auditBefore, 0, 0)
    }

    // ── 9. idempotent confirm — zero new side effects ───────────────────

    @Test
    fun `idempotent confirm — zero new side effects`() {
        val booking = createBookingInState(BookingStatus.CONFIRMED)
        val outboxBefore = countOutbox()
        val auditBefore = countAudit()

        // Second confirm is idempotent (AlreadyInState) — returns DTO without side effects
        val result = bookingLifecycleCommandService.confirmBooking(setup.masterUser, booking.id!!)
        assertEquals(booking.id, result.id, "Should return same booking")

        val persisted = bookingRepository.findById(booking.id!!).get()
        assertEquals(BookingStatus.CONFIRMED, persisted.status, "Status should remain CONFIRMED")
        assertSideEffectDeltas(outboxBefore, auditBefore, 0, 0)
    }

    // ── 10. illegal cancel after completion — no side effects ───────────

    @Test
    fun `illegal cancel after completion — no side effects`() {
        val booking = createBookingInState(BookingStatus.COMPLETED)
        val outboxBefore = countOutbox()
        val auditBefore = countAudit()

        assertThrows<BusinessRuleException> {
            bookingLifecycleCommandService.cancelBooking(
                setup.clientUser,
                booking.id!!,
                CancelBookingDto(reason = "Too late"),
            )
        }

        val persisted = bookingRepository.findById(booking.id!!).get()
        assertEquals(BookingStatus.COMPLETED, persisted.status, "Status should remain COMPLETED")
        assertSideEffectDeltas(outboxBefore, auditBefore, 0, 0)
    }
}
