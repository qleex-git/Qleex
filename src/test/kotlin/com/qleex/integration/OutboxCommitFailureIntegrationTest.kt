package com.qleex.integration

import com.qleex.bookings.BookingService
import com.qleex.bookings.dto.CreateBookingDto
import com.qleex.common.outbox.DomainEventHandler
import com.qleex.common.outbox.DomainEventType
import com.qleex.common.outbox.OutboxProcessingService
import com.qleex.common.outbox.OutboxRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.transaction.interceptor.TransactionAspectSupport
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/**
 * H1 — exercises the `committed=false` recovery path against REAL Postgres (the unit tests
 * simulate a commit failure with a mock TransactionManager). A test handler marks the ambient
 * per-event transaction rollback-only, so `perEventTx`'s commit fails with a genuine
 * UnexpectedRollbackException — the exact class of failure recordFailureInNewTx exists for.
 * We then assert the failure was re-recorded in a fresh transaction: retryCount advanced and the
 * event was NOT marked processed, so at-least-once + dead-letter progress hold even when the
 * per-event transaction is doomed.
 */
@Import(OutboxCommitFailureIntegrationTest.FailingHandlerConfig::class)
class OutboxCommitFailureIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var bookingService: BookingService

    @Autowired lateinit var outboxProcessingService: OutboxProcessingService

    @Autowired lateinit var outboxRepository: OutboxRepository

    @TestConfiguration
    class FailingHandlerConfig {
        @Bean
        fun rollbackMarkingHandler(): DomainEventHandler = object : DomainEventHandler {
            override fun supportedTypes() = setOf(DomainEventType.BOOKING_CREATED)
            override fun handle(type: DomainEventType, payload: String) {}
            override fun handle(type: DomainEventType, payload: String, outboxEventId: UUID) {
                // Poison the ambient per-event tx so its COMMIT throws — no exception is raised
                // here, mirroring a handler DB write that silently marked the tx rollback-only.
                TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()
            }
        }
    }

    private fun futureMonday10am() =
        LocalDate.now().plusWeeks(2)
            .with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))
            .atTime(10, 0).atZone(ZoneId.of("Europe/Moscow")).toInstant()

    @Test
    fun `a per-event commit failure is recovered in a fresh tx (retryCount advances, not processed)`() {
        val setup = setupMasterWithSchedule()
        bookingService.createBooking(
            setup.clientUser,
            CreateBookingDto(masterId = setup.masterId, serviceId = setup.serviceId, startsAt = futureMonday10am()),
        )
        val eventId = outboxRepository.findAll().first { it.processedAt == null }.id!!

        outboxProcessingService.processEvents()

        val row = outboxRepository.findById(eventId).orElseThrow()
        assertNull(row.processedAt, "a rolled-back event must not be marked processed")
        assertEquals(1, row.retryCount, "recordFailureInNewTx must advance retryCount in a fresh tx")
        assertNotNull(row.lastFailedAt)
        // recordFailureInNewTx clears the claim ⇒ immediately reclaimable on the next tick.
        assertNull(row.claimedAt)
        assertTrue(
            outboxRepository.findClaimableForUpdate(Instant.now().minusSeconds(300), 100).any { it.id == eventId },
        )
    }
}
