package com.qleex.salons

import com.qleex.bookings.SlotAvailabilityService
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.fixtures.TestIdHelper
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class CrossMasterRecoveryServiceTest {

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var salonMasterRepository: SalonMasterRepository

    @Mock lateinit var salonMasterServiceRepository: SalonMasterServiceRepository

    @Mock lateinit var slotAvailabilityService: SlotAvailabilityService

    private lateinit var service: CrossMasterRecoveryService

    private val ownerUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.MASTER)
    private val otherUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000009"), role = Role.MASTER)
    private val client = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000301"), role = Role.CLIENT)

    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")
    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000100")
    private val salonMasterId = UUID.fromString("00000000-0000-0000-0000-000000000201")

    private fun setId(entity: Any, id: UUID) = TestIdHelper.setId(entity, id)

    private fun salon(owner: com.qleex.users.entity.User = ownerUser): Salon {
        val s = Salon(name = "Test Salon", owner = owner, city = "Moscow")
        setId(s, salonId)
        return s
    }

    private fun salonMaster(salon: Salon): SalonMaster {
        val sm = SalonMaster(salon = salon, displayName = "Мастер")
        setId(sm, salonMasterId)
        return sm
    }

    /** A booking attached to [salonMaster], in [status]. */
    private fun salonBooking(salonMaster: SalonMaster?, status: BookingStatus): Booking {
        val master = MasterTestFixtures.masterProfile()
        val svc = MasterTestFixtures.masterService(master)
        val booking = Booking(
            client = client,
            master = master,
            service = svc,
            startsAt = Instant.parse("2030-06-01T10:00:00Z"),
            endsAt = Instant.parse("2030-06-01T11:00:00Z"),
            status = status,
            servicePriceSnapshotKopecks = svc.priceKopecks,
            depositPercentSnapshot = 20,
            salonMaster = salonMaster,
        )
        setId(booking, bookingId)
        return booking
    }

    @org.junit.jupiter.api.BeforeEach
    fun setUp() {
        service = CrossMasterRecoveryService(
            bookingRepository, salonMasterRepository, salonMasterServiceRepository,
            slotAvailabilityService, Clock.systemUTC(),
        )
    }

    @Test
    fun `throws NotFound when the booking does not exist`() {
        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.empty())

        assertThrows<NotFoundException> { service.suggestAlternatives(bookingId, ownerUser) }
    }

    @Test
    fun `throws NotFound when the booking is not a salon booking (no salonMaster)`() {
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(salonBooking(salonMaster = null, status = BookingStatus.CONFIRMED)))

        assertThrows<NotFoundException> { service.suggestAlternatives(bookingId, ownerUser) }
        verifyNoInteractions(slotAvailabilityService)
    }

    @Test
    fun `throws NotFound when the caller is not the salon owner (owner-only guard)`() {
        val s = salon(owner = ownerUser)
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(salonBooking(salonMaster(s), status = BookingStatus.CONFIRMED)))

        // otherUser is NOT the salon owner → must look like "not found", never leaks another tenant's data.
        assertThrows<NotFoundException> { service.suggestAlternatives(bookingId, otherUser) }
        verify(salonMasterRepository, never()).findAllBySalonIdAndIsActiveTrueOrderBySortOrder(any())
        verifyNoInteractions(slotAvailabilityService)
    }

    @Test
    fun `throws BusinessRule when the booking is in a terminal status (only active are recoverable)`() {
        val s = salon(owner = ownerUser)
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(salonBooking(salonMaster(s), status = BookingStatus.COMPLETED)))

        assertThrows<BusinessRuleException> { service.suggestAlternatives(bookingId, ownerUser) }
        verifyNoInteractions(slotAvailabilityService)
    }

    @Test
    fun `throws BusinessRule for a cancelled booking`() {
        val s = salon(owner = ownerUser)
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(salonBooking(salonMaster(s), status = BookingStatus.CANCELLED)))

        assertThrows<BusinessRuleException> { service.suggestAlternatives(bookingId, ownerUser) }
    }

    @Test
    fun `returns empty buckets when the salon has no other active masters`() {
        val s = salon(owner = ownerUser)
        whenever(bookingRepository.findById(bookingId))
            .thenReturn(Optional.of(salonBooking(salonMaster(s), status = BookingStatus.CONFIRMED)))
        // Only the booking's own master is active → no alternatives possible.
        whenever(salonMasterRepository.findAllBySalonIdAndIsActiveTrueOrderBySortOrder(salonId))
            .thenReturn(listOf(salonMaster(s)))

        val result = service.suggestAlternatives(bookingId, ownerUser)

        org.junit.jupiter.api.Assertions.assertTrue(result.sameDayOptions.isEmpty())
        org.junit.jupiter.api.Assertions.assertTrue(result.samePriceOptions.isEmpty())
        org.junit.jupiter.api.Assertions.assertNull(result.earliestOption)
        org.junit.jupiter.api.Assertions.assertNull(result.balancedOption)
        verifyNoInteractions(slotAvailabilityService)
    }
}
