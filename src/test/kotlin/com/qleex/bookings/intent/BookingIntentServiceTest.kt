package com.qleex.bookings.intent

import com.qleex.bookings.intent.dto.CreateBookingIntentDto
import com.qleex.bookings.intent.entity.BookingIntent
import com.qleex.bookings.intent.enums.BookingIntentStatus
import com.qleex.bookings.intent.repository.BookingIntentRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.*
import java.util.*

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class BookingIntentServiceTest {

    @Mock lateinit var intentRepository: BookingIntentRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    private lateinit var service: BookingIntentService

    private val now = Instant.parse("2026-03-23T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val intentId = UUID.fromString("00000000-0000-0000-0000-000000000030")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = "UTC")
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(ms, serviceId)
        return ms
    }

    private fun testIntent(
        status: BookingIntentStatus = BookingIntentStatus.ACTIVE,
        notificationAttempts: Int = 0,
    ): BookingIntent {
        val master = testMasterProfile()
        val svc = testMasterService(master)
        val intent = BookingIntent(
            client = clientUser, master = master, service = svc,
            desiredStart = now.plusSeconds(3600),
            status = status,
            notificationAttempts = notificationAttempts,
        )
        setId(intent, intentId)
        return intent
    }

    @BeforeEach
    fun setUp() {
        service = BookingIntentService(intentRepository, masterProfileRepository, masterServiceRepository, clock)
        whenever(intentRepository.save(any<BookingIntent>())).thenAnswer { it.arguments[0] }
    }

    @Test
    fun `recordIntent creates new intent`() {
        val master = testMasterProfile()
        val svc = testMasterService(master)
        val desiredStart = now.plusSeconds(3600)
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(intentRepository.findOpenByClientAndChoice(any(), any(), any(), any(), any())).thenReturn(null)

        val dto = CreateBookingIntentDto(masterId = masterId, serviceId = serviceId, desiredStart = desiredStart)
        val result = service.recordIntent(clientUser, dto)

        assertEquals(BookingIntentStatus.ACTIVE, result.status)
        assertEquals(desiredStart, result.desiredStart)
        verify(intentRepository).save(any<BookingIntent>())
    }

    @Test
    fun `recordIntent reuses existing open intent`() {
        val master = testMasterProfile()
        val svc = testMasterService(master)
        val desiredStart = now.plusSeconds(3600)
        val existing = testIntent()
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(intentRepository.findOpenByClientAndChoice(clientId, masterId, serviceId, desiredStart, BookingIntentService.OPEN_STATUSES))
            .thenReturn(existing)

        val dto = CreateBookingIntentDto(masterId = masterId, serviceId = serviceId, desiredStart = desiredStart)
        val result = service.recordIntent(clientUser, dto)

        assertEquals(intentId, result.id)
        assertEquals(now, result.updatedAt)
    }

    @Test
    fun `recordIntent rejects past time`() {
        val pastTime = now.plusSeconds(60) // Only 1 min ahead, less than 30 min minimum
        val dto = CreateBookingIntentDto(masterId = masterId, serviceId = serviceId, desiredStart = pastTime)

        assertThrows(BusinessRuleException::class.java) {
            service.recordIntent(clientUser, dto)
        }
    }

    @Test
    fun `dismissIntent sets DISMISSED`() {
        val intent = testIntent(BookingIntentStatus.ACTIVE)
        whenever(intentRepository.findById(intentId)).thenReturn(Optional.of(intent))

        service.dismissIntent(clientUser, intentId)

        assertEquals(BookingIntentStatus.DISMISSED, intent.status)
        assertNotNull(intent.dismissedAt)
    }

    @Test
    fun `dismissIntent idempotent for non-open status`() {
        val intent = testIntent(BookingIntentStatus.CONVERTED)
        whenever(intentRepository.findById(intentId)).thenReturn(Optional.of(intent))

        service.dismissIntent(clientUser, intentId)

        assertEquals(BookingIntentStatus.CONVERTED, intent.status) // unchanged
    }

    @Test
    fun `convertFromBooking from ACTIVE`() {
        val intent = testIntent(BookingIntentStatus.ACTIVE)
        val desiredStart = intent.desiredStart
        whenever(intentRepository.findForConversion(clientId, masterId, serviceId, desiredStart, BookingIntentService.OPEN_STATUSES))
            .thenReturn(intent)

        service.convertFromBooking(clientId, masterId, serviceId, desiredStart, bookingId)

        assertEquals(BookingIntentStatus.CONVERTED, intent.status)
        assertEquals(bookingId, intent.convertedBookingId)
        assertNotNull(intent.convertedAt)
    }

    @Test
    fun `convertFromBooking from NOTIFIED`() {
        val intent = testIntent(BookingIntentStatus.NOTIFIED)
        val desiredStart = intent.desiredStart
        whenever(intentRepository.findForConversion(clientId, masterId, serviceId, desiredStart, BookingIntentService.OPEN_STATUSES))
            .thenReturn(intent)

        service.convertFromBooking(clientId, masterId, serviceId, desiredStart, bookingId)

        assertEquals(BookingIntentStatus.CONVERTED, intent.status)
        assertEquals(bookingId, intent.convertedBookingId)
    }

    @Test
    fun `convertFromBooking idempotent when already converted with same bookingId`() {
        val intent = testIntent(BookingIntentStatus.CONVERTED)
        intent.convertedBookingId = bookingId
        val desiredStart = intent.desiredStart
        whenever(intentRepository.findForConversion(clientId, masterId, serviceId, desiredStart, BookingIntentService.OPEN_STATUSES))
            .thenReturn(intent)

        service.convertFromBooking(clientId, masterId, serviceId, desiredStart, bookingId)

        // No save should happen since already converted with same booking
        verify(intentRepository, never()).save(any<BookingIntent>())
    }

    @Test
    fun `claimForNotification transitions ACTIVE to NOTIFIED`() {
        val intent = testIntent(BookingIntentStatus.ACTIVE)

        val claimed = service.claimForNotification(intent)

        assertTrue(claimed)
        assertEquals(BookingIntentStatus.NOTIFIED, intent.status)
        assertEquals(1, intent.notificationAttempts)
        assertNotNull(intent.notifiedAt)
    }

    @Test
    fun `claimForNotification returns false for non-ACTIVE`() {
        val intent = testIntent(BookingIntentStatus.NOTIFIED)

        val claimed = service.claimForNotification(intent)

        assertFalse(claimed)
        assertEquals(BookingIntentStatus.NOTIFIED, intent.status) // unchanged
    }

    @Test
    fun `expireBatch sets EXPIRED for open intents`() {
        val active = testIntent(BookingIntentStatus.ACTIVE)
        val notified = testIntent(BookingIntentStatus.NOTIFIED)
        setId(notified, UUID.fromString("00000000-0000-0000-0000-000000000031"))

        service.expireBatch(listOf(active, notified))

        assertEquals(BookingIntentStatus.EXPIRED, active.status)
        assertEquals(BookingIntentStatus.EXPIRED, notified.status)
        verify(intentRepository).saveAll(any<List<BookingIntent>>())
    }

    @Test
    fun `dismissIntent throws for wrong client`() {
        val otherClient = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000099"), role = Role.CLIENT)
        val intent = testIntent(BookingIntentStatus.ACTIVE)
        whenever(intentRepository.findById(intentId)).thenReturn(Optional.of(intent))

        assertThrows(NotFoundException::class.java) {
            service.dismissIntent(otherClient, intentId)
        }
    }
}
