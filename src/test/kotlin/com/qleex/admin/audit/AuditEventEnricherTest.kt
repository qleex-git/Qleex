package com.qleex.admin.audit

import com.qleex.audit.AuditEvent
import com.qleex.bookings.entity.Booking
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.bookings.repository.BookingRepository
import com.qleex.users.entity.User
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import tools.jackson.databind.json.JsonMapper
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class AuditEventEnricherTest {

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var bookingRepository: BookingRepository

    private val enricher by lazy {
        AuditEventEnricher(userRepository, masterServiceRepository, masterProfileRepository, bookingRepository, JsonMapper.builder().build())
    }

    private val actorId = UUID.fromString("9a20066b-0c0e-43d5-b935-118c9c0e814e")
    private val clientId = UUID.fromString("9ec2c777-1c9e-4918-9e18-3170385028d2")
    private val serviceId = UUID.fromString("016b9e4b-0f55-4505-9af3-674c3c50b2a7")
    private val bookingId = UUID.fromString("d3f254c8-e885-4cbf-9fbf-2453b42ccc66")
    private val eventId = UUID.fromString("11111111-1111-4111-8111-111111111111")

    @Test
    fun `walk-in event gets a human title and resolved refs, resolving each type once`() {
        val event = AuditEvent(
            action = "BOOKING_WALK_IN_CREATED",
            actorId = actorId,
            entityType = "BOOKING",
            entityId = bookingId.toString(),
            metadata = """{"clientId":"$clientId","serviceId":"$serviceId","startsAt":"2026-07-20T09:30:00Z","source":"WALK_IN","stubCreated":true}""",
            id = eventId,
        )
        // Build entity mocks BEFORE stubbing the repos — a mock<>{} builder inside a
        // whenever(...) doReturn expression nests stubbing and trips Mockito.
        val clientMock = mock<User> { on { id } doReturn clientId; on { name } doReturn "Анна Петрова" }
        val serviceMock = mock<MasterService> { on { id } doReturn serviceId; on { name } doReturn "Маникюр" }
        val bookingMock = mock<Booking> { on { id } doReturn bookingId; on { bookingNumber } doReturn 42L }
        // Actor is supplied via actorsById; only its name is read.
        val actorMock = mock<User> { on { name } doReturn "Валерия" }
        whenever(userRepository.findAllById(any())) doReturn mutableListOf(clientMock)
        whenever(masterServiceRepository.findAllById(any())) doReturn mutableListOf(serviceMock)
        whenever(bookingRepository.findAllById(any())) doReturn mutableListOf(bookingMock)

        val dto = enricher.enrich(listOf(event), mapOf(actorId to actorMock)).single()

        assertNotNull(dto.title)
        assertTrue(dto.title!!.startsWith("Валерия — живая запись: клиент Анна Петрова, услуга «Маникюр», "), dto.title)
        assertTrue(dto.title!!.contains("12:30 МСК"), dto.title)

        val refs = dto.resolvedRefs.orEmpty().associateBy { it.key }
        assertEquals("Анна Петрова", refs["clientId"]?.name)
        assertEquals(clientId.toString(), refs["clientId"]?.id)
        assertEquals("CLIENT", refs["clientId"]?.type)
        assertEquals("Маникюр", refs["serviceId"]?.name)
        assertEquals("Q-00042", refs["entity"]?.name)
        assertEquals("BOOKING", refs["entity"]?.type)

        // No N+1: exactly one batch query per referenced entity type; master profile untouched.
        verify(userRepository, times(1)).findAllById(any())
        verify(masterServiceRepository, times(1)).findAllById(any())
        verify(bookingRepository, times(1)).findAllById(any())
        verifyNoInteractions(masterProfileRepository)
    }

    @Test
    fun `unresolved client keeps the id and renders a short id in the title`() {
        val event = AuditEvent(
            action = "PACKAGE_ISSUED",
            actorId = actorId,
            entityType = "MASTER",
            entityId = UUID.randomUUID().toString(),
            metadata = """{"clientId":"$clientId","sessions":10}""",
            id = eventId,
        )
        // Client not found -> empty result.
        whenever(userRepository.findAllById(any())) doReturn mutableListOf<User>()

        val dto = enricher.enrich(listOf(event), emptyMap()).single()

        assertTrue(dto.title!!.contains("клиент #9ec2c777"), dto.title)
        assertTrue(dto.title!!.contains("сеансов 10"), dto.title)
        val clientRef = dto.resolvedRefs.orEmpty().single { it.key == "clientId" }
        assertEquals(clientId.toString(), clientRef.id) // raw id kept
        assertNull(clientRef.name) // but unresolved
    }

    @Test
    fun `event without a descriptor and non-booking entity is left un-enriched`() {
        val event = AuditEvent(action = "OTP_REQUESTED", entityType = "AUTH", entityId = "phone", metadata = """{"type":"PHONE"}""", id = eventId)

        val dto = enricher.enrich(listOf(event), emptyMap()).single()

        assertNull(dto.title)
        assertNull(dto.resolvedRefs)
        verifyNoInteractions(userRepository, masterServiceRepository, masterProfileRepository, bookingRepository)
    }

    @Test
    fun `empty page short-circuits with no queries`() {
        assertTrue(enricher.enrich(emptyList(), emptyMap()).isEmpty())
        verifyNoInteractions(userRepository, masterServiceRepository, masterProfileRepository, bookingRepository)
    }
}
