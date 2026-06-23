package com.qleex.integration

import com.qleex.bookings.MasterIncomeQueries
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.payments.entity.Payment
import com.qleex.payments.enums.PaymentRole
import com.qleex.payments.enums.PaymentStatus
import com.qleex.payments.repository.PaymentRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Фаза 0 — realized income must be offline-safe: a completed booking counts even with no captured
 * payment (the RU default), net of discount; a captured deposit overrides the snapshot; NO_SHOW /
 * not-yet-COMPLETED bookings are excluded. Verifies [MasterIncomeQueries] against real Postgres.
 */
class MasterIncomeQueriesIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var bookingRepository: BookingRepository

    @Autowired lateinit var paymentRepository: PaymentRepository

    @Autowired lateinit var incomeQueries: MasterIncomeQueries

    @Test
    fun `realized income blends captured payments with offline snapshot net of discount`() {
        val setup = setupMasterWithSchedule()
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()
        val client = setup.clientUser

        val from = Instant.now().minus(30, ChronoUnit.DAYS)
        val to = Instant.now().plus(1, ChronoUnit.DAYS)

        fun completed(snapshot: Long, discount: Long, daysAgo: Long): Booking =
            bookingRepository.saveAndFlush(
                Booking(
                    client = client,
                    master = master,
                    service = service,
                    startsAt = Instant.now().minus(daysAgo, ChronoUnit.DAYS),
                    endsAt = Instant.now().minus(daysAgo, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                    status = BookingStatus.COMPLETED,
                    servicePriceSnapshotKopecks = snapshot,
                    bookingNumber = bookingRepository.nextBookingNumber(),
                ).apply {
                    discountAmountKopecks = discount
                    completedAt = Instant.now().minus(daysAgo, ChronoUnit.DAYS)
                },
            )

        // b1 — completed WITH a captured deposit of 130000 → income = captured (overrides snapshot).
        val b1 = completed(snapshot = 150_000, discount = 0, daysAgo = 7)
        paymentRepository.saveAndFlush(
            Payment(booking = b1, amountKopecks = 150_000, status = PaymentStatus.CAPTURED).apply {
                role = PaymentRole.DEPOSIT
                capturedAmountKopecks = 130_000
            },
        )

        // b2 — completed OFFLINE (no payment), 100000 snapshot − 20000 discount → income = 80000.
        completed(snapshot = 100_000, discount = 20_000, daysAgo = 5)

        // b3 — NO_SHOW: excluded entirely.
        bookingRepository.saveAndFlush(
            Booking(
                client = client, master = master, service = service,
                startsAt = Instant.now().minus(3, ChronoUnit.DAYS),
                endsAt = Instant.now().minus(3, ChronoUnit.DAYS).plus(1, ChronoUnit.HOURS),
                status = BookingStatus.NO_SHOW,
                servicePriceSnapshotKopecks = 999_999,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ).apply { noShowAt = Instant.now().minus(3, ChronoUnit.DAYS) },
        )

        // b4 — CONFIRMED (not yet completed): excluded.
        bookingRepository.saveAndFlush(
            Booking(
                client = client, master = master, service = service,
                startsAt = Instant.now().plus(2, ChronoUnit.HOURS),
                endsAt = Instant.now().plus(3, ChronoUnit.HOURS),
                status = BookingStatus.CONFIRMED,
                servicePriceSnapshotKopecks = 999_999,
                bookingNumber = bookingRepository.nextBookingNumber(),
            ),
        )

        // captured 130000 + offline net 80000 = 210000; NO_SHOW / CONFIRMED excluded.
        assertEquals(210_000L, incomeQueries.incomeKopecks(setup.masterId, from, to))
        assertEquals(2L, incomeQueries.completedCount(setup.masterId, from, to))

        // Per-service rolls up to the same total (both completed bookings share one service).
        assertEquals(210_000L, incomeQueries.incomeByService(setup.masterId, from, to)[setup.serviceId])

        // Per-day sums back to the period total and only the two completed bookings contribute.
        val byDay = incomeQueries.incomeByDay(setup.masterId, from, to)
        assertEquals(210_000L, byDay.sumOf { it.incomeKopecks })
        assertEquals(2, byDay.sumOf { it.completedCount })
    }
}
