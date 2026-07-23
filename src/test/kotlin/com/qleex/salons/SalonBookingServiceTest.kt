package com.qleex.salons

import com.qleex.bookings.BookingReadEnrichmentService
import com.qleex.bookings.BookingService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.salons.repository.SalonResourceRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.salons.dto.CreateSalonBookingDto
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class SalonBookingServiceTest {

    @Mock lateinit var salonRepository: SalonRepository

    @Mock lateinit var salonMasterRepository: SalonMasterRepository

    @Mock lateinit var salonMasterServiceRepository: SalonMasterServiceRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var salonResourceRepository: SalonResourceRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var bookingReadEnrichmentService: BookingReadEnrichmentService

    @Mock lateinit var bookingService: BookingService

    private lateinit var service: SalonBookingService

    private val client = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000301"), role = Role.CLIENT)
    private val ownerUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"), role = Role.MASTER)

    private val salonId = UUID.fromString("00000000-0000-0000-0000-000000000100")
    private val otherSalonId = UUID.fromString("00000000-0000-0000-0000-000000000199")
    private val salonMasterId = UUID.fromString("00000000-0000-0000-0000-000000000201")
    private val salonServiceId = UUID.fromString("00000000-0000-0000-0000-000000000401")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun salon(id: UUID = salonId, active: Boolean = true): Salon {
        val s = Salon(name = "Test Salon", owner = ownerUser, city = "Moscow")
        s.isActive = active
        setId(s, id)
        return s
    }

    private fun salonMaster(salon: Salon, id: UUID = salonMasterId, active: Boolean = true): SalonMaster {
        val sm = SalonMaster(salon = salon, displayName = "Мастер")
        sm.isActive = active
        setId(sm, id)
        return sm
    }

    private fun dto() = CreateSalonBookingDto(
        salonId = salonId,
        salonMasterId = salonMasterId,
        salonServiceId = salonServiceId,
        startsAt = Instant.parse("2030-06-01T10:00:00Z"),
    )

    @org.junit.jupiter.api.BeforeEach
    fun setUp() {
        service = SalonBookingService(
            salonRepository, salonMasterRepository, salonMasterServiceRepository, salonResourceRepository,
            masterProfileRepository, masterServiceRepository, bookingRepository, bookingReadEnrichmentService,
            bookingService,
        )
    }

    @Test
    fun `setBookingResource throws NotFound when the owner has no salon`() {
        whenever(salonRepository.findByOwnerId(ownerUser.id!!)).thenReturn(null)

        assertThrows<NotFoundException> {
            service.setBookingResource(ownerUser, UUID.randomUUID(), UUID.randomUUID())
        }
        verify(bookingRepository, never()).saveAndFlush(any())
    }

    @Test
    fun `throws NotFound when the salon master belongs to a different salon (cross-tenant guard)`() {
        val targetSalon = salon(id = salonId)
        // The salon master is wired to a DIFFERENT salon than the one being booked.
        val foreignSalon = salon(id = otherSalonId)
        val crossTenantMaster = salonMaster(foreignSalon, id = salonMasterId)

        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(targetSalon))
        whenever(salonMasterRepository.findById(salonMasterId)).thenReturn(Optional.of(crossTenantMaster))

        assertThrows<NotFoundException> { service.createSalonBooking(client, dto()) }

        verify(bookingService, never()).createBooking(any(), any(), anyOrNull(), anyOrNull())
        // Never even reaches the assignment lookup.
        verify(salonMasterServiceRepository, never()).findBySalonMasterIdAndSalonServiceId(any(), any())
    }

    @Test
    fun `throws NotFound when the salon does not exist`() {
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.empty())

        assertThrows<NotFoundException> { service.createSalonBooking(client, dto()) }
        verify(bookingService, never()).createBooking(any(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `throws BusinessRule when the salon is inactive`() {
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon(active = false)))

        assertThrows<BusinessRuleException> { service.createSalonBooking(client, dto()) }
        verify(bookingService, never()).createBooking(any(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `throws NotFound when the salon master does not exist`() {
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(salon()))
        whenever(salonMasterRepository.findById(salonMasterId)).thenReturn(Optional.empty())

        assertThrows<NotFoundException> { service.createSalonBooking(client, dto()) }
        verify(bookingService, never()).createBooking(any(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `throws BusinessRule when the salon master is inactive`() {
        val s = salon()
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(s))
        whenever(salonMasterRepository.findById(salonMasterId)).thenReturn(Optional.of(salonMaster(s, active = false)))

        assertThrows<BusinessRuleException> { service.createSalonBooking(client, dto()) }
        verify(bookingService, never()).createBooking(any(), any(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `throws NotFound when no service assignment exists for this master`() {
        val s = salon()
        whenever(salonRepository.findById(salonId)).thenReturn(Optional.of(s))
        whenever(salonMasterRepository.findById(salonMasterId)).thenReturn(Optional.of(salonMaster(s)))
        whenever(salonMasterServiceRepository.findBySalonMasterIdAndSalonServiceId(salonMasterId, salonServiceId))
            .thenReturn(null)

        assertThrows<NotFoundException> { service.createSalonBooking(client, dto()) }
        verify(bookingService, never()).createBooking(any(), any(), anyOrNull(), anyOrNull())
    }
}
