package com.qleex.clientnotes.importing

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.importing.dto.AddPastVisitDto
import com.qleex.clientnotes.importing.entity.ImportedVisit
import com.qleex.clientnotes.importing.enums.ImportSource
import com.qleex.clientnotes.importing.repository.ImportedVisitRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PastVisitServiceTest {

    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var importedVisitRepository: ImportedVisitRepository
    @Mock lateinit var auditService: AuditService
    private val objectMapper = tools.jackson.databind.json.JsonMapper.builder().build()

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val visitId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private val now = Instant.parse("2026-06-22T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val pastVisit = now.minusSeconds(7 * 24 * 3600) // a week ago

    @BeforeEach
    fun setUp() {
        val master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        // save() echoes the entity but with a generated id (JPA assigns it on flush).
        whenever(importedVisitRepository.save(any<ImportedVisit>())).thenAnswer { inv ->
            val v = inv.arguments[0] as ImportedVisit
            ImportedVisit(
                masterId = v.masterId, clientId = v.clientId, serviceName = v.serviceName,
                startsAt = v.startsAt, priceKopecks = v.priceKopecks, source = v.source,
                importBatchId = v.importBatchId, id = visitId,
            )
        }
    }

    private fun service(enabled: Boolean = true) = PastVisitService(
        userRepository, bookingRepository, masterProfileRepository, importedVisitRepository,
        ImportProperties(enabled = enabled), auditService, objectMapper, clock,
    )

    private fun registeredClient() = testUser(id = clientId, role = Role.CLIENT).apply { contactKind = ContactKind.REGISTERED }

    private fun ownStub() = testUser(id = clientId, role = Role.CLIENT).apply {
        contactKind = ContactKind.STUB
        createdByMasterId = masterId
    }

    @Test
    fun `addPastVisit records an imported_visit(MANUAL) for a client with booking history`() {
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(registeredClient()))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)

        val result = service().addPastVisit(masterUser, clientId, AddPastVisitDto("  Стрижка  ", pastVisit, 1500))

        assertEquals(visitId, result.id)
        verify(importedVisitRepository).save(
            argThat<ImportedVisit> {
                this.masterId == masterId && clientId == this.clientId && serviceName == "Стрижка" &&
                    startsAt == pastVisit && priceKopecks == 150_000L && source == ImportSource.MANUAL && importBatchId == null
            },
        )
        // log(...) has 7 nullable params after entityId — Kotlin fills the unset 4 with null, and
        // mockito-kotlin any() (→ any(Class)) does NOT match null, so use anyOrNull() for them.
        verify(auditService).log(
            eq("CLIENT_PAST_VISIT_ADDED"), eq(masterUserId),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `addPastVisit accepts an own live STUB client with no booking history`() {
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(ownStub()))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(false)

        service().addPastVisit(masterUser, clientId, AddPastVisitDto("Маникюр", pastVisit, 0))

        verify(importedVisitRepository).save(argThat<ImportedVisit> { priceKopecks == 0L && source == ImportSource.MANUAL })
    }

    @Test
    fun `addPastVisit rejects a visit in the future`() {
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(registeredClient()))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)

        assertThrows<BusinessRuleException> {
            service().addPastVisit(masterUser, clientId, AddPastVisitDto("Стрижка", now.plusSeconds(3600), 1000))
        }
        verify(importedVisitRepository, never()).save(any())
    }

    @Test
    fun `addPastVisit rejects when the import flag is OFF`() {
        assertThrows<BusinessRuleException> {
            service(enabled = false).addPastVisit(masterUser, clientId, AddPastVisitDto("Стрижка", pastVisit, 1000))
        }
        verify(importedVisitRepository, never()).save(any())
    }

    @Test
    fun `addPastVisit rejects a client not owned by this master`() {
        // Registered client, no booking history with this master → not ours.
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(registeredClient()))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(false)

        assertThrows<NotFoundException> {
            service().addPastVisit(masterUser, clientId, AddPastVisitDto("Стрижка", pastVisit, 1000))
        }
        verify(importedVisitRepository, never()).save(any())
    }

    @Test
    fun `addPastVisit rejects a tombstoned stub (merged away)`() {
        val merged = ownStub().apply { mergedIntoUserId = UUID.fromString("00000000-0000-0000-0000-0000000000bb") }
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(merged))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(false)

        assertThrows<NotFoundException> {
            service().addPastVisit(masterUser, clientId, AddPastVisitDto("Стрижка", pastVisit, 1000))
        }
        verify(importedVisitRepository, never()).save(any())
    }
}
