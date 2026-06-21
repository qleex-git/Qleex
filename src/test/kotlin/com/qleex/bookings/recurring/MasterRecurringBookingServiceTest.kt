package com.qleex.bookings.recurring

import com.qleex.audit.AuditService
import com.qleex.bookings.recurring.dto.MasterRecurringBookingDto
import com.qleex.bookings.recurring.entity.RecurringBooking
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.NotFoundException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.testUser
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Instant
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MasterRecurringBookingServiceTest {

    @Mock lateinit var recurringBookingService: RecurringBookingService
    @Mock lateinit var masterProfileRepository: com.qleex.masters.repository.MasterProfileRepository
    @Mock lateinit var masterServiceRepository: com.qleex.masters.repository.MasterServiceRepository
    @Mock lateinit var userRepository: com.qleex.users.repository.UserRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var auditService: AuditService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private lateinit var service: MasterRecurringBookingService
    private lateinit var master: com.qleex.masters.entity.MasterProfile
    private lateinit var svc: com.qleex.masters.entity.MasterService

    @BeforeEach
    fun setUp() {
        master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId)
        svc = MasterTestFixtures.masterService(master = master, id = serviceId)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        service = MasterRecurringBookingService(
            recurringBookingService, masterProfileRepository, masterServiceRepository, userRepository, bookingRepository, auditService,
        )
    }

    private fun dto() = MasterRecurringBookingDto(
        clientId = clientId, serviceId = serviceId, startsAt = Instant.parse("2026-06-08T10:00:00Z"), intervalWeeks = 1,
    )

    @Test
    fun `creates a series for an existing client of this master`() {
        val client = testUser(id = clientId, role = Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(client))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        val series = mock<RecurringBooking> { on { id } doReturn UUID.randomUUID() }
        whenever(recurringBookingService.createSeries(eq(client), eq(master), eq(svc), any(), any())).thenReturn(series)

        service.createForClient(masterUser, dto())

        verify(recurringBookingService).createSeries(eq(client), eq(master), eq(svc), any(), any())
    }

    @Test
    fun `allows this master's own STUB client`() {
        val stub = testUser(id = clientId, role = Role.CLIENT).apply {
            contactKind = ContactKind.STUB
            createdByMasterId = masterId
        }
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(stub))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(false)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        val series = mock<RecurringBooking> { on { id } doReturn UUID.randomUUID() }
        whenever(recurringBookingService.createSeries(any(), any(), any(), any(), any())).thenReturn(series)

        service.createForClient(masterUser, dto())

        verify(recurringBookingService).createSeries(eq(stub), eq(master), eq(svc), any(), any())
    }

    @Test
    fun `rejects a client that is not this master's`() {
        val client = testUser(id = clientId, role = Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(client))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(false)

        assertThrows(NotFoundException::class.java) { service.createForClient(masterUser, dto()) }
        verify(recurringBookingService, never()).createSeries(any(), any(), any(), any(), any())
    }

    @Test
    fun `rejects an unknown service`() {
        val client = testUser(id = clientId, role = Role.CLIENT)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(client))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) { service.createForClient(masterUser, dto()) }
        verify(recurringBookingService, never()).createSeries(any(), any(), any(), any(), any())
    }
}
