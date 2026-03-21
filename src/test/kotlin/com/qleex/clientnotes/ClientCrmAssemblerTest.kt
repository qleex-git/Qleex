package com.qleex.clientnotes

import com.qleex.bookings.repository.BookingRepository
import com.qleex.bookings.repository.ClientCountProjection
import com.qleex.clientnotes.dto.LastVisitNoteProjection
import com.qleex.clientnotes.dto.VisitDateProjection
import com.qleex.clientnotes.enums.ClientRiskLevel
import com.qleex.clientnotes.enums.ClientSegment
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class ClientCrmAssemblerTest {

    @Mock lateinit var clientNoteRepository: ClientNoteRepository
    @Mock lateinit var clientTagAssignmentRepository: ClientTagAssignmentRepository
    @Mock lateinit var bookingRepository: BookingRepository

    private lateinit var assembler: ClientCrmAssembler

    private val now = Instant.parse("2025-06-01T12:00:00Z")

    @BeforeEach
    fun setUp() {
        assembler = ClientCrmAssembler(clientNoteRepository, clientTagAssignmentRepository, bookingRepository)
    }

    // --- Segment tests ---

    @Test
    fun `segment NEW for 0 completed visits`() {
        val segment = assembler.computeSegment(0, null, now)
        assertEquals(ClientSegment.NEW, segment)
    }

    @Test
    fun `segment RETURNING for 1-3 completed visits`() {
        val lastVisit = now.minus(10, ChronoUnit.DAYS)
        assertEquals(ClientSegment.RETURNING, assembler.computeSegment(1, lastVisit, now))
        assertEquals(ClientSegment.RETURNING, assembler.computeSegment(2, lastVisit, now))
        assertEquals(ClientSegment.RETURNING, assembler.computeSegment(3, lastVisit, now))
    }

    @Test
    fun `segment LOYAL for 4+ completed visits`() {
        val lastVisit = now.minus(10, ChronoUnit.DAYS)
        assertEquals(ClientSegment.LOYAL, assembler.computeSegment(4, lastVisit, now))
        assertEquals(ClientSegment.LOYAL, assembler.computeSegment(10, lastVisit, now))
    }

    @Test
    fun `segment LAPSED overrides when last visit 60+ days ago`() {
        val lastVisit = now.minus(60, ChronoUnit.DAYS)
        assertEquals(ClientSegment.LAPSED, assembler.computeSegment(5, lastVisit, now))
        assertEquals(ClientSegment.LAPSED, assembler.computeSegment(1, lastVisit, now))
    }

    @Test
    fun `segment not LAPSED when last visit 59 days ago`() {
        val lastVisit = now.minus(59, ChronoUnit.DAYS)
        assertEquals(ClientSegment.LOYAL, assembler.computeSegment(5, lastVisit, now))
    }

    // --- RiskLevel tests ---

    @Test
    fun `riskLevel LOW for 0 completed visits`() {
        val risk = assembler.computeRiskLevel(0, null, null, null, now)
        assertEquals(ClientRiskLevel.LOW, risk)
    }

    @Test
    fun `riskLevel LOW when last visit within 45 days and no prediction`() {
        val lastVisit = now.minus(30, ChronoUnit.DAYS)
        val risk = assembler.computeRiskLevel(3, lastVisit, null, null, now)
        assertEquals(ClientRiskLevel.LOW, risk)
    }

    @Test
    fun `riskLevel MEDIUM when last visit 46-60 days ago and no prediction`() {
        val lastVisit = now.minus(50, ChronoUnit.DAYS)
        val risk = assembler.computeRiskLevel(3, lastVisit, null, null, now)
        assertEquals(ClientRiskLevel.MEDIUM, risk)
    }

    @Test
    fun `riskLevel HIGH when last visit 61+ days ago and no prediction`() {
        val lastVisit = now.minus(65, ChronoUnit.DAYS)
        val risk = assembler.computeRiskLevel(3, lastVisit, null, null, now)
        assertEquals(ClientRiskLevel.HIGH, risk)
    }

    @Test
    fun `riskLevel HIGH when overdue 14+ days`() {
        val predicted = LocalDate.of(2025, 5, 1)
        val risk = assembler.computeRiskLevel(3, now.minus(30, ChronoUnit.DAYS), predicted, 31, now)
        assertEquals(ClientRiskLevel.HIGH, risk)
    }

    @Test
    fun `riskLevel MEDIUM when overdue 1-13 days`() {
        val predicted = LocalDate.of(2025, 5, 28)
        val risk = assembler.computeRiskLevel(3, now.minus(30, ChronoUnit.DAYS), predicted, 4, now)
        assertEquals(ClientRiskLevel.MEDIUM, risk)
    }

    @Test
    fun `riskLevel LOW when prediction exists and not overdue`() {
        val predicted = LocalDate.of(2025, 7, 1)
        val risk = assembler.computeRiskLevel(3, now.minus(20, ChronoUnit.DAYS), predicted, null, now)
        assertEquals(ClientRiskLevel.LOW, risk)
    }

    // --- Interval computation ---

    @Test
    fun `avgInterval computed from 3 visits`() {
        val dates = listOf(
            Instant.parse("2025-03-01T10:00:00Z"),
            Instant.parse("2025-04-01T10:00:00Z"), // 31 days
            Instant.parse("2025-05-01T10:00:00Z"), // 30 days
        )
        val interval = assembler.computeInterval(dates)
        assertEquals(30, interval) // avg of 31 and 30 = 30.5 → 30
    }

    @Test
    fun `avgInterval null when less than 2 visits`() {
        assertNull(assembler.computeInterval(emptyList()))
        assertNull(assembler.computeInterval(listOf(Instant.now())))
    }

    // --- Prediction ---

    @Test
    fun `predictedNextVisit = lastVisit + avgInterval`() {
        val lastVisit = Instant.parse("2025-05-01T10:00:00Z")
        val predicted = assembler.computePrediction(lastVisit, 28)
        assertEquals(LocalDate.of(2025, 5, 29), predicted)
    }

    @Test
    fun `predictedNextVisit null when no data`() {
        assertNull(assembler.computePrediction(null, 28))
        assertNull(assembler.computePrediction(Instant.now(), null))
    }

    // --- Overdue ---

    @Test
    fun `overdueByDays correct when past predicted`() {
        val predicted = LocalDate.of(2025, 5, 25)
        // now is 2025-06-01, so 7 days overdue
        val overdue = assembler.computeOverdue(predicted, now)
        assertEquals(7, overdue)
    }

    @Test
    fun `overdueByDays null when not overdue`() {
        val predicted = LocalDate.of(2025, 6, 15)
        assertNull(assembler.computeOverdue(predicted, now))
    }

    @Test
    fun `overdueByDays null when no prediction`() {
        assertNull(assembler.computeOverdue(null, now))
    }
}
