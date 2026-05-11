package com.qleex.salons

import com.qleex.bookings.repository.BookingRepository
import com.qleex.salons.dto.SalonAlertSeverity
import com.qleex.salons.dto.SalonAlertType
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.springframework.data.domain.PageImpl
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class SalonAlertServiceTest {

    @Mock lateinit var salonRepository: SalonRepository

    @Mock lateinit var salonMasterRepository: SalonMasterRepository

    @Mock lateinit var bookingRepository: BookingRepository

    private val now = Instant.parse("2025-06-15T12:00:00Z")
    private val today: LocalDate = LocalDate.of(2025, 6, 15)
    private val fixedClock = Clock.fixed(now, ZoneOffset.UTC)

    private lateinit var service: SalonAlertService

    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000100")
    private val ownerId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val owner = testUser(id = ownerId, role = Role.MASTER)

    @BeforeEach
    fun setUp() {
        service = SalonAlertService(salonRepository, salonMasterRepository, bookingRepository, fixedClock)
    }

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun sampleSalon(active: Boolean = true): Salon =
        Salon(name = "Test Salon", owner = owner, isActive = active).apply { setId(this, salonId) }

    private fun sampleMaster(
        mid: UUID,
        active: Boolean = true,
        vacStart: LocalDate? = null,
        vacEnd: LocalDate? = null,
    ): SalonMaster {
        val m = SalonMaster(
            salon = sampleSalon(),
            displayName = "Master",
            isActive = active,
            vacationStart = vacStart,
            vacationEnd = vacEnd,
        )
        setId(m, mid)
        return m
    }

    @Test
    fun `getAlertsForSalon returns empty list when salon not found`() {
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.empty())

        val result = service.getAlertsForSalon(salonId)

        assertTrue(result.isEmpty())
    }

    @Test
    fun `inactive salon raises CRITICAL SALON_INACTIVE alert`() {
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(sampleSalon(active = false)))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)).thenReturn(emptyList())

        val alerts = service.getAlertsForSalon(salonId)

        val alert = alerts.single { it.type == SalonAlertType.SALON_INACTIVE }
        assertEquals(SalonAlertSeverity.CRITICAL, alert.severity)
    }

    @Test
    fun `all masters on vacation raises ALL_MASTERS_ON_VACATION alert`() {
        val mid = UUID.fromString("00000000-0000-0000-0000-000000000201")
        val masters = listOf(
            sampleMaster(mid, vacStart = today.minusDays(1), vacEnd = today.plusDays(5)),
        )
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(sampleSalon()))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)).thenReturn(masters)
        whenever(bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(any(), any())).thenReturn(10L)
        whenever(bookingRepository.countBySalonMasterIdInAndStatusAndCreatedAtAfter(any(), any(), any())).thenReturn(0L)

        val alerts = service.getAlertsForSalon(salonId)

        assertTrue(alerts.any { it.type == SalonAlertType.ALL_MASTERS_ON_VACATION })
    }

    @Test
    fun `not all on vacation does not raise vacation alert`() {
        val mid1 = UUID.fromString("00000000-0000-0000-0000-000000000201")
        val mid2 = UUID.fromString("00000000-0000-0000-0000-000000000202")
        val masters = listOf(
            sampleMaster(mid1, vacStart = today.minusDays(1), vacEnd = today.plusDays(5)),
            sampleMaster(mid2, vacStart = null, vacEnd = null),
        )
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(sampleSalon()))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)).thenReturn(masters)
        whenever(bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(any(), any())).thenReturn(10L)
        whenever(bookingRepository.countBySalonMasterIdInAndStatusAndCreatedAtAfter(any(), any(), any())).thenReturn(0L)

        val alerts = service.getAlertsForSalon(salonId)

        assertFalse(alerts.any { it.type == SalonAlertType.ALL_MASTERS_ON_VACATION })
    }

    @Test
    fun `zero bookings in 30 days raises NO_BOOKINGS_30D alert`() {
        val mid = UUID.fromString("00000000-0000-0000-0000-000000000201")
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(sampleSalon()))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(listOf(sampleMaster(mid)))
        whenever(bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(any(), any())).thenReturn(0L)

        val alerts = service.getAlertsForSalon(salonId)

        assertTrue(alerts.any { it.type == SalonAlertType.NO_BOOKINGS_30D })
        verify(bookingRepository, never()).countBySalonMasterIdInAndStatusAndCreatedAtAfter(any(), any(), any())
    }

    @Test
    fun `cancellation rate above 30 percent raises CRITICAL alert`() {
        val mid = UUID.fromString("00000000-0000-0000-0000-000000000201")
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(sampleSalon()))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(listOf(sampleMaster(mid)))
        whenever(bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(any(), any())).thenReturn(10L)
        whenever(bookingRepository.countBySalonMasterIdInAndStatusAndCreatedAtAfter(any(), eq("CANCELLED"), any()))
            .thenReturn(4L) // 40%

        val alerts = service.getAlertsForSalon(salonId)

        val alert = alerts.single { it.type == SalonAlertType.HIGH_CANCELLATION_RATE }
        assertEquals(SalonAlertSeverity.CRITICAL, alert.severity)
        assertTrue(alert.message.contains("40"))
    }

    @Test
    fun `cancellation rate between 15 and 30 percent raises WARNING alert`() {
        val mid = UUID.fromString("00000000-0000-0000-0000-000000000201")
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(sampleSalon()))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(listOf(sampleMaster(mid)))
        whenever(bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(any(), any())).thenReturn(10L)
        whenever(bookingRepository.countBySalonMasterIdInAndStatusAndCreatedAtAfter(any(), eq("CANCELLED"), any()))
            .thenReturn(2L) // 20%

        val alerts = service.getAlertsForSalon(salonId)

        val alert = alerts.single { it.type == SalonAlertType.HIGH_CANCELLATION_RATE }
        assertEquals(SalonAlertSeverity.WARNING, alert.severity)
    }

    @Test
    fun `cancellation rate below 15 percent does not raise alert`() {
        val mid = UUID.fromString("00000000-0000-0000-0000-000000000201")
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(sampleSalon()))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(listOf(sampleMaster(mid)))
        whenever(bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(any(), any())).thenReturn(10L)
        whenever(bookingRepository.countBySalonMasterIdInAndStatusAndCreatedAtAfter(any(), eq("CANCELLED"), any()))
            .thenReturn(1L) // 10%

        val alerts = service.getAlertsForSalon(salonId)

        assertFalse(alerts.any { it.type == SalonAlertType.HIGH_CANCELLATION_RATE })
    }

    @Test
    fun `cancellation rate not evaluated when fewer than 6 bookings`() {
        val mid = UUID.fromString("00000000-0000-0000-0000-000000000201")
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(sampleSalon()))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(listOf(sampleMaster(mid)))
        whenever(bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(any(), any())).thenReturn(5L)

        val alerts = service.getAlertsForSalon(salonId)

        assertFalse(alerts.any { it.type == SalonAlertType.HIGH_CANCELLATION_RATE })
        verify(bookingRepository, never()).countBySalonMasterIdInAndStatusAndCreatedAtAfter(any(), any(), any())
    }

    @Test
    fun `alerts are sorted by severity descending`() {
        val mid = UUID.fromString("00000000-0000-0000-0000-000000000201")
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(sampleSalon(active = false)))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(listOf(sampleMaster(mid)))
        whenever(bookingRepository.countBySalonMasterIdInAndCreatedAtAfter(any(), any())).thenReturn(0L)

        val alerts = service.getAlertsForSalon(salonId)

        // CRITICAL should come first (higher ordinal)
        assertTrue(alerts.size >= 2)
        for (i in 0 until alerts.size - 1) {
            assertTrue(alerts[i].severity.ordinal >= alerts[i + 1].severity.ordinal)
        }
    }

    @Test
    fun `getAlertsForAllSalons aggregates alerts across active salons`() {
        whenever(salonRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(sampleSalon())))
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(sampleSalon()))
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId)).thenReturn(emptyList())

        val result = service.getAlertsForAllSalons()

        assertNotNull(result)
        verify(salonRepository).findAllByIsActiveTrue(any())
    }
}
