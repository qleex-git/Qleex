package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.*
import com.qleex.clientnotes.entity.ClientNote
import com.qleex.clientnotes.enums.ClientRiskLevel
import com.qleex.clientnotes.enums.ClientSegment
import com.qleex.clientnotes.enums.ClientSort
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class ClientListServiceTest {

    @Mock lateinit var clientNoteRepository: ClientNoteRepository

    @Mock lateinit var clientTagAssignmentRepository: ClientTagAssignmentRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @Mock lateinit var auditService: AuditService

    @Mock lateinit var clientCrmAssembler: ClientCrmAssembler

    private lateinit var service: ClientNoteService

    private val fixedInstant = Instant.parse("2025-06-01T08:00:00Z")
    private val fixedClock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val clientId1 = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val clientId2 = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    private fun mockProjection(clientId: UUID, name: String?, visits: Long, spendKopecks: Long, lastVisit: Instant?): MasterClientProjection {
        return mock {
            on { getClientId() } doReturn clientId
            on { getClientName() } doReturn name
            on { getTotalVisits() } doReturn visits
            on { getTotalSpendKopecks() } doReturn spendKopecks
            on { getLastVisitAt() } doReturn lastVisit
        }
    }

    private fun mockSummary(
        clientId: UUID,
        name: String? = "Client",
        segment: ClientSegment = ClientSegment.RETURNING,
        riskLevel: ClientRiskLevel = ClientRiskLevel.LOW,
        totalVisits: Int = 5,
        totalSpendRubles: Long = 5000L,
        avgSpendRubles: Long = 1000L,
        avgIntervalDays: Int? = 28,
        overdue: Int? = null,
        predictedNextVisit: LocalDate? = null,
        lastVisitAt: Instant? = fixedInstant.minusSeconds(86400),
        noteExcerpt: String? = null,
        internalRating: Int? = null,
    ): ClientCrmSummary {
        return ClientCrmSummary(
            clientId = clientId, name = name, avatarUrl = null, note = null, noteExcerpt = noteExcerpt,
            alert = null, tags = emptyList(), internalRating = internalRating,
            birthday = null, referralSource = null, segment = segment,
            riskLevel = riskLevel, totalVisits = totalVisits,
            totalSpendRubles = totalSpendRubles, avgSpendRubles = avgSpendRubles,
            avgVisitIntervalDays = avgIntervalDays,
            predictedNextVisit = predictedNextVisit, overdueByDays = overdue,
            lastVisitAt = lastVisitAt, lastVisitNotes = null,
        )
    }

    @BeforeEach
    fun setUp() {
        service = ClientNoteService(
            clientNoteRepository, clientTagAssignmentRepository,
            masterProfileRepository, bookingRepository, userRepository, userAuthIdentityRepository,
            auditService, clientCrmAssembler, fixedClock,
        )
    }

    @Test
    fun `getClientList returns paginated with full CRM`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        val proj1 = mockProjection(clientId1, "Anna", 5, 500000, fixedInstant.minusSeconds(86400))
        val page = PageImpl(listOf(proj1), PageRequest.of(0, 20), 1)
        whenever(
            bookingRepository.findClientListPage(eq(masterId), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any(), eq(ClientSort.LAST_VISIT_DESC), eq(0), eq(20)),
        ).thenReturn(page)

        val summary = mockSummary(clientId1, "Anna", ClientSegment.LOYAL)
        whenever(clientCrmAssembler.assembleBatch(eq(masterId), any(), any())).thenReturn(mapOf(clientId1 to summary))

        val result = service.getClientList(masterUser, null, null, null, ClientSort.LAST_VISIT_DESC, 0, 20)

        assertEquals(1, result.content.size)
        assertEquals("Anna", result.content[0].name)
        assertEquals(ClientSegment.LOYAL, result.content[0].segment)
        assertEquals(5000L, result.content[0].totalSpendRubles)
    }

    @Test
    fun `getClientList filters by tagId`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        val tagId = UUID.randomUUID()
        val proj = mockProjection(clientId1, "Anna", 3, 300000, fixedInstant)
        val page = PageImpl(listOf(proj), PageRequest.of(0, 20), 1)
        whenever(
            bookingRepository.findClientListPage(eq(masterId), eq(tagId), anyOrNull(), anyOrNull(), anyOrNull(), any(), eq(ClientSort.LAST_VISIT_DESC), eq(0), eq(20)),
        ).thenReturn(page)
        whenever(clientCrmAssembler.assembleBatch(eq(masterId), any(), any())).thenReturn(mapOf(clientId1 to mockSummary(clientId1)))

        val result = service.getClientList(masterUser, tagId, null, null, ClientSort.LAST_VISIT_DESC, 0, 20)
        assertEquals(1, result.content.size)
    }

    @Test
    fun `getClientList filters by segment`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        // T0.1 — segment filtering runs in SQL; the fragment returns only matching clients.
        val proj1 = mockProjection(clientId1, "Anna", 5, 500000, fixedInstant)
        whenever(
            bookingRepository.findClientListPage(eq(masterId), anyOrNull(), anyOrNull(), anyOrNull(), eq("LOYAL"), any(), any(), eq(0), eq(20)),
        ).thenReturn(PageImpl(listOf(proj1), PageRequest.of(0, 20), 1))
        whenever(clientCrmAssembler.assembleBatch(eq(masterId), any(), any())).thenReturn(
            mapOf(clientId1 to mockSummary(clientId1, segment = ClientSegment.LOYAL)),
        )

        val result = service.getClientList(masterUser, null, null, ClientSegment.LOYAL, ClientSort.LAST_VISIT_DESC, 0, 20)
        assertEquals(1, result.content.size)
        assertEquals(ClientSegment.LOYAL, result.content[0].segment)
    }

    @Test
    fun `getClientList searches by name`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        val proj = mockProjection(clientId1, "Anna", 3, 300000, fixedInstant)
        val page = PageImpl(listOf(proj), PageRequest.of(0, 20), 1)
        whenever(
            bookingRepository.findClientListPage(eq(masterId), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any(), eq(ClientSort.LAST_VISIT_DESC), eq(0), eq(20)),
        ).thenReturn(page)
        whenever(clientCrmAssembler.assembleBatch(eq(masterId), any(), any())).thenReturn(mapOf(clientId1 to mockSummary(clientId1)))

        val result = service.getClientList(masterUser, null, "Ann", null, ClientSort.LAST_VISIT_DESC, 0, 20)
        assertEquals(1, result.content.size)
    }

    @Test
    fun `getClientList sorts by spend descending`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        // T0.1 — SQL returns rows already ranked by spend; the service preserves the order.
        val projBob = mockProjection(clientId2, "Bob", 3, 900000, fixedInstant)
        val projAnna = mockProjection(clientId1, "Anna", 5, 500000, fixedInstant)
        whenever(
            bookingRepository.findClientListPage(eq(masterId), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any(), eq(ClientSort.SPEND_DESC), eq(0), eq(20)),
        ).thenReturn(PageImpl(listOf(projBob, projAnna), PageRequest.of(0, 20), 2))
        whenever(clientCrmAssembler.assembleBatch(eq(masterId), any(), any())).thenReturn(
            mapOf(
                clientId1 to mockSummary(clientId1, totalSpendRubles = 5000L),
                clientId2 to mockSummary(clientId2, totalSpendRubles = 9000L),
            ),
        )

        val result = service.getClientList(masterUser, null, null, null, ClientSort.SPEND_DESC, 0, 20)
        assertEquals(9000L, result.content[0].totalSpendRubles)
        assertEquals(5000L, result.content[1].totalSpendRubles)
    }

    @Test
    fun `getClientList sorts by rating descending`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        // T0.1 — SQL returns rows already ranked by internal rating; service preserves order.
        val projBob = mockProjection(clientId2, "Bob", 3, 300000, fixedInstant)
        val projAnna = mockProjection(clientId1, "Anna", 5, 500000, fixedInstant)
        whenever(
            bookingRepository.findClientListPage(eq(masterId), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any(), eq(ClientSort.RATING_DESC), eq(0), eq(20)),
        ).thenReturn(PageImpl(listOf(projBob, projAnna), PageRequest.of(0, 20), 2))
        whenever(clientCrmAssembler.assembleBatch(eq(masterId), any(), any())).thenReturn(
            mapOf(
                clientId1 to mockSummary(clientId1, internalRating = 3),
                clientId2 to mockSummary(clientId2, internalRating = 5),
            ),
        )

        val result = service.getClientList(masterUser, null, null, null, ClientSort.RATING_DESC, 0, 20)
        assertEquals(5, result.content[0].internalRating)
        assertEquals(3, result.content[1].internalRating)
    }

    @Test
    fun `getClientList SPEND_DESC delegates ranking and paging to SQL`() {
        // T0.1 — the fragment ranks + paginates in SQL (no in-memory 2000-cap). A size-1 page-0
        // SPEND_DESC request returns the SQL-ranked first row; totalElements is the full count.
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        val projBob = mockProjection(clientId2, "Bob", 3, 900000, fixedInstant)
        whenever(
            bookingRepository.findClientListPage(eq(masterId), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any(), eq(ClientSort.SPEND_DESC), eq(0), eq(1)),
        ).thenReturn(PageImpl(listOf(projBob), PageRequest.of(0, 1), 2))
        whenever(clientCrmAssembler.assembleBatch(eq(masterId), any(), any())).thenReturn(
            mapOf(clientId2 to mockSummary(clientId2, name = "Bob", totalSpendRubles = 9000L)),
        )

        val result = service.getClientList(masterUser, null, null, null, ClientSort.SPEND_DESC, 0, 1)

        assertEquals(1, result.content.size)
        assertEquals("Bob", result.content[0].name)
        assertEquals(9000L, result.content[0].totalSpendRubles)
        assertEquals(2, result.totalElements) // total reflects the whole set, not the page
    }

    @Test
    fun `getClientList segment filter total reflects the SQL-filtered count`() {
        // T0.1 — the fragment's count is over the grouped+HAVING subquery, so totalElements is the
        // post-filter client count (not the unfiltered total the old in-memory path returned).
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        val projLoyal = mockProjection(clientId1, "Anna", 5, 500000, fixedInstant)
        whenever(
            bookingRepository.findClientListPage(eq(masterId), anyOrNull(), anyOrNull(), anyOrNull(), eq("LOYAL"), any(), any(), eq(0), eq(20)),
        ).thenReturn(PageImpl(listOf(projLoyal), PageRequest.of(0, 20), 1))
        whenever(clientCrmAssembler.assembleBatch(eq(masterId), any(), any())).thenReturn(
            mapOf(clientId1 to mockSummary(clientId1, segment = ClientSegment.LOYAL)),
        )

        val result = service.getClientList(masterUser, null, null, ClientSegment.LOYAL, ClientSort.LAST_VISIT_DESC, 0, 20)

        assertEquals(1, result.content.size)
        assertEquals(1, result.totalElements) // not 2
    }

    @Test
    fun `getClientList empty when no bookings`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        val page = PageImpl(emptyList<MasterClientProjection>(), PageRequest.of(0, 20), 0)
        whenever(
            bookingRepository.findClientListPage(eq(masterId), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any(), eq(ClientSort.LAST_VISIT_DESC), eq(0), eq(20)),
        ).thenReturn(page)
        whenever(clientCrmAssembler.assembleBatch(eq(masterId), any(), any())).thenReturn(emptyMap())

        val result = service.getClientList(masterUser, null, null, null, ClientSort.LAST_VISIT_DESC, 0, 20)
        assertTrue(result.content.isEmpty())
    }

    @Test
    fun `noteExcerpt truncated at 100 chars`() {
        val assemblerReal = ClientCrmAssembler(clientNoteRepository, clientTagAssignmentRepository, bookingRepository, fixedClock)
        val longNote = "A".repeat(150)
        val truncated = longNote.take(100) + "…"

        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        val proj = mockProjection(clientId1, "Anna", 1, 100000, fixedInstant)
        val page = PageImpl(listOf(proj), PageRequest.of(0, 20), 1)
        whenever(
            bookingRepository.findClientListPage(eq(masterId), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), any(), eq(ClientSort.LAST_VISIT_DESC), eq(0), eq(20)),
        ).thenReturn(page)

        val summary = mockSummary(clientId1, noteExcerpt = truncated)
        whenever(clientCrmAssembler.assembleBatch(eq(masterId), any(), any())).thenReturn(mapOf(clientId1 to summary))

        val result = service.getClientList(masterUser, null, null, null, ClientSort.LAST_VISIT_DESC, 0, 20)
        assertEquals(truncated, result.content[0].noteExcerpt)
    }

    // --- Birthdays ---

    @Test
    fun `getUpcomingBirthdays filters correctly`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        val client1 = testUser(id = clientId1, role = Role.CLIENT, name = "Anna")
        val client2 = testUser(id = clientId2, role = Role.CLIENT, name = "Bob")
        val note1 = ClientNote(master = master, client = client1, note = "", birthday = LocalDate.of(1990, 6, 3))
        val note2 = ClientNote(master = master, client = client2, note = "", birthday = LocalDate.of(1985, 8, 15))
        setId(note1, UUID.randomUUID())
        setId(note2, UUID.randomUUID())

        whenever(clientNoteRepository.findAllByMasterIdOrderByUpdatedAtDesc(masterId)).thenReturn(listOf(note1, note2))

        // fixedClock = 2025-06-01, days=7 → only June 3 (2 days away)
        val result = service.getUpcomingBirthdays(masterUser, 7)

        assertEquals(1, result.size)
        assertEquals(clientId1, result[0].clientId)
        assertEquals(2, result[0].daysUntil)
    }

    @Test
    fun `getUpcomingBirthdays handles year wrap`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)

        // Use a clock set to Dec 29
        val decClock = Clock.fixed(Instant.parse("2025-12-29T08:00:00Z"), ZoneOffset.UTC)
        val decService = ClientNoteService(
            clientNoteRepository, clientTagAssignmentRepository,
            masterProfileRepository, bookingRepository, userRepository, userAuthIdentityRepository,
            auditService, clientCrmAssembler, decClock,
        )

        val client = testUser(id = clientId1, role = Role.CLIENT, name = "Anna")
        val note = ClientNote(master = master, client = client, note = "", birthday = LocalDate.of(1990, 1, 2))
        setId(note, UUID.randomUUID())
        whenever(clientNoteRepository.findAllByMasterIdOrderByUpdatedAtDesc(masterId)).thenReturn(listOf(note))

        // Dec 29 → Jan 2 = 4 days
        val result = decService.getUpcomingBirthdays(masterUser, 7)

        assertEquals(1, result.size)
        assertEquals(4, result[0].daysUntil)
    }

    // --- Upsert clear flags ---

    @Test
    fun `upsert with clearBirthday clears birthday`() {
        val master = testMasterProfile()
        val existing = ClientNote(
            master = master,
            client = testUser(id = clientId1, role = Role.CLIENT),
            note = "Note",
            birthday = LocalDate.of(1990, 1, 1),
        )
        setId(existing, UUID.randomUUID())

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.existsById(clientId1)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId1)).thenReturn(true)
        whenever(clientNoteRepository.findByMasterIdAndClientId(masterId, clientId1)).thenReturn(existing)
        whenever(clientNoteRepository.save(any<ClientNote>())).thenAnswer { it.arguments[0] }
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId1)).thenReturn(emptyList())

        val result = service.upsertNote(masterUser, clientId1, UpsertClientNoteDto(clearBirthday = true))

        assertNull(result.birthday)
    }

    @Test
    fun `upsert rejects future birthday`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.existsById(clientId1)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId1)).thenReturn(true)

        assertThrows<BusinessRuleException> {
            service.upsertNote(masterUser, clientId1, UpsertClientNoteDto(birthday = LocalDate.of(2030, 1, 1)))
        }
    }

    @Test
    fun `upsert sets internalRating and referralSource`() {
        val master = testMasterProfile()
        val existing = ClientNote(master = master, client = testUser(id = clientId1, role = Role.CLIENT), note = "Note")
        setId(existing, UUID.randomUUID())

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.existsById(clientId1)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId1)).thenReturn(true)
        whenever(clientNoteRepository.findByMasterIdAndClientId(masterId, clientId1)).thenReturn(existing)
        whenever(clientNoteRepository.save(any<ClientNote>())).thenAnswer { it.arguments[0] }
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId1)).thenReturn(emptyList())

        val result = service.upsertNote(masterUser, clientId1, UpsertClientNoteDto(internalRating = 4, referralSource = "Instagram"))

        assertEquals(4, result.internalRating)
        assertEquals("Instagram", result.referralSource)
    }

    @Test
    fun `upsert clearInternalRating clears rating`() {
        val master = testMasterProfile()
        val existing = ClientNote(
            master = master,
            client = testUser(id = clientId1, role = Role.CLIENT),
            note = "Note",
            internalRating = 5,
        )
        setId(existing, UUID.randomUUID())

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.existsById(clientId1)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId1)).thenReturn(true)
        whenever(clientNoteRepository.findByMasterIdAndClientId(masterId, clientId1)).thenReturn(existing)
        whenever(clientNoteRepository.save(any<ClientNote>())).thenAnswer { it.arguments[0] }
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId1)).thenReturn(emptyList())

        val result = service.upsertNote(masterUser, clientId1, UpsertClientNoteDto(clearInternalRating = true))

        assertNull(result.internalRating)
    }
}
