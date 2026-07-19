package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.UpsertClientNoteDto
import com.qleex.clientnotes.entity.ClientNote
import com.qleex.clientnotes.enums.ClientGender
import com.qleex.clientnotes.entity.ClientTagAssignment
import com.qleex.clientnotes.entity.MasterTag
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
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
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.*

@ExtendWith(MockitoExtension::class)
class ClientNoteServiceTest {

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
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val noteId = UUID.fromString("00000000-0000-0000-0000-000000000030")

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)
    private val clientUser = testUser(id = clientId, role = Role.CLIENT)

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

    @BeforeEach
    fun setUp() {
        service = ClientNoteService(
            clientNoteRepository, clientTagAssignmentRepository,
            masterProfileRepository, bookingRepository, userRepository, userAuthIdentityRepository,
            auditService, clientCrmAssembler, fixedClock,
        )
    }

    @Test
    fun `upsert creates new note`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.existsById(clientId)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(clientNoteRepository.findByMasterIdAndClientId(masterId, clientId)).thenReturn(null)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(clientUser)) // upsert loads the client to build a new note
        whenever(clientNoteRepository.save(any<ClientNote>())).thenAnswer {
            val note = it.arguments[0] as ClientNote
            setId(note, noteId)
            note
        }
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId)).thenReturn(emptyList())

        val result = service.upsertNote(masterUser, clientId, UpsertClientNoteDto(note = "Prefers short hair", alert = null))

        assertEquals(clientId, result.clientId)
        assertEquals("Prefers short hair", result.note)
        assertNull(result.alert)
        verify(auditService).log(eq("CLIENT_NOTE_UPSERT"), eq(masterUserId), eq("CLIENT_NOTE"), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    /**
     * Import semantics (Phase 2, decision 3): a re-import may FILL what the master has not written,
     * but must never overwrite what they have. The file is almost always older than their own work —
     * silently replacing yesterday's note with a stale comment from the previous CRM is the worst
     * outcome this feature can produce.
     */
    @Test
    fun `fillEmptyOnly keeps the master's own data and fills only the blanks`() {
        val master = testMasterProfile()
        val existing = ClientNote(
            master = master, client = clientUser,
            note = "Заметка мастера", alert = null, birthday = null,
        )
        setId(existing, noteId)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.existsById(clientId)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(clientNoteRepository.findByMasterIdAndClientId(masterId, clientId)).thenReturn(existing)
        whenever(clientNoteRepository.save(any<ClientNote>())).thenAnswer { it.arguments[0] }
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId)).thenReturn(emptyList())

        val result = service.upsertNote(
            masterUser, clientId,
            UpsertClientNoteDto(
                note = "Старый комментарий из YCLIENTS",
                birthday = LocalDate.of(1990, 7, 4),
                gender = ClientGender.FEMALE,
                discountPercent = 10,
            ),
            fillEmptyOnly = true,
        )

        assertEquals("Заметка мастера", result.note) // NOT overwritten
        assertEquals(LocalDate.of(1990, 7, 4), result.birthday) // blank → filled
        assertEquals(ClientGender.FEMALE, result.gender)
        assertEquals(10, result.discountPercent)
    }

    @Test
    fun `without fillEmptyOnly the file value replaces what is there (explicit overwrite)`() {
        val master = testMasterProfile()
        val existing = ClientNote(master = master, client = clientUser, note = "Заметка мастера")
        setId(existing, noteId)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.existsById(clientId)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(clientNoteRepository.findByMasterIdAndClientId(masterId, clientId)).thenReturn(existing)
        whenever(clientNoteRepository.save(any<ClientNote>())).thenAnswer { it.arguments[0] }
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId)).thenReturn(emptyList())

        val result = service.upsertNote(
            masterUser, clientId, UpsertClientNoteDto(note = "Из файла"), fillEmptyOnly = false,
        )

        assertEquals("Из файла", result.note)
    }

    @Test
    fun `upsert updates existing note`() {
        val master = testMasterProfile()
        val existing = ClientNote(master = master, client = clientUser, note = "Old note", alert = "Old alert")
        setId(existing, noteId)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.existsById(clientId)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(clientNoteRepository.findByMasterIdAndClientId(masterId, clientId)).thenReturn(existing)
        whenever(clientNoteRepository.save(any<ClientNote>())).thenAnswer { it.arguments[0] }
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId)).thenReturn(emptyList())

        val result = service.upsertNote(masterUser, clientId, UpsertClientNoteDto(note = "New note", alert = null))

        assertEquals("New note", result.note)
        assertEquals("Old alert", result.alert) // alert not changed (null = don't change)
    }

    @Test
    fun `upsert sets alert`() {
        val master = testMasterProfile()
        val existing = ClientNote(master = master, client = clientUser, note = "Note")
        setId(existing, noteId)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.existsById(clientId)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(clientNoteRepository.findByMasterIdAndClientId(masterId, clientId)).thenReturn(existing)
        whenever(clientNoteRepository.save(any<ClientNote>())).thenAnswer { it.arguments[0] }
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId)).thenReturn(emptyList())

        val result = service.upsertNote(masterUser, clientId, UpsertClientNoteDto(note = null, alert = "Allergy to bleach"))

        assertEquals("Note", result.note) // note not changed
        assertEquals("Allergy to bleach", result.alert)
    }

    @Test
    fun `upsert clears alert with empty string`() {
        val master = testMasterProfile()
        val existing = ClientNote(master = master, client = clientUser, note = "Note", alert = "Old alert")
        setId(existing, noteId)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.existsById(clientId)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(clientNoteRepository.findByMasterIdAndClientId(masterId, clientId)).thenReturn(existing)
        whenever(clientNoteRepository.save(any<ClientNote>())).thenAnswer { it.arguments[0] }
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId)).thenReturn(emptyList())

        val result = service.upsertNote(masterUser, clientId, UpsertClientNoteDto(note = null, alert = ""))

        assertNull(result.alert) // empty string clears alert
    }

    @Test
    fun `upsert fails when no booking with client`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.existsById(clientId)).thenReturn(true)
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(false)
        // T1.1 — no booking → upsertNote loads the user to check the stub-relax; a REGISTERED client
        // (not this master's stub) still requires a booking → BusinessRuleException.
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(clientUser))

        assertThrows<BusinessRuleException> {
            service.upsertNote(masterUser, clientId, UpsertClientNoteDto(note = "Test", alert = null))
        }
    }

    @Test
    fun `getClientCard returns note and tags`() {
        val master = testMasterProfile()
        val note = ClientNote(master = master, client = clientUser, note = "Likes blue", alert = "Allergy")
        setId(note, noteId)
        val tag = MasterTag(master = master, name = "VIP", color = "#FF0000")
        val tagId = UUID.fromString("00000000-0000-0000-0000-000000000050")
        setId(tag, tagId)
        val assignment = ClientTagAssignment(master = master, client = clientUser, tag = tag)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(clientNoteRepository.findByMasterIdAndClientId(masterId, clientId)).thenReturn(note)
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId)).thenReturn(listOf(assignment))

        val result = service.getClientCard(masterUser, clientId)

        assertNotNull(result)
        assertEquals("Likes blue", result!!.note)
        assertEquals("Allergy", result.alert)
        assertEquals(1, result.tags.size)
        assertEquals("VIP", result.tags[0].name)
    }

    @Test
    fun `getClientCard returns null when no data`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(clientNoteRepository.findByMasterIdAndClientId(masterId, clientId)).thenReturn(null)
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId)).thenReturn(emptyList())

        val result = service.getClientCard(masterUser, clientId)
        assertNull(result)
    }

    @Test
    fun `getAllNotes returns ordered notes with tags`() {
        val master = testMasterProfile()
        val client2Id = UUID.fromString("00000000-0000-0000-0000-000000000003")
        val client2 = testUser(id = client2Id, role = Role.CLIENT)
        val note1 = ClientNote(master = master, client = clientUser, note = "Note 1", updatedAt = Instant.parse("2025-06-01T10:00:00Z"))
        setId(note1, noteId)
        val note2Id = UUID.fromString("00000000-0000-0000-0000-000000000031")
        val note2 = ClientNote(master = master, client = client2, note = "Note 2", updatedAt = Instant.parse("2025-06-01T09:00:00Z"))
        setId(note2, note2Id)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(clientNoteRepository.findAllByMasterIdOrderByUpdatedAtDesc(masterId)).thenReturn(listOf(note1, note2))
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientIdIn(eq(masterId), any())).thenReturn(emptyList())

        val result = service.getAllNotes(masterUser)

        assertEquals(2, result.size)
        assertEquals("Note 1", result[0].note)
        assertEquals("Note 2", result[1].note)
    }

    @Test
    fun `deleteNote removes and audits`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(clientNoteRepository.deleteByMasterIdAndClientId(masterId, clientId)).thenReturn(1L)

        service.deleteNote(masterUser, clientId)

        verify(clientNoteRepository).deleteByMasterIdAndClientId(masterId, clientId)
        verify(auditService).log(eq("CLIENT_NOTE_DELETED"), eq(masterUserId), eq("CLIENT_NOTE"), eq(clientId.toString()), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `deleteNote throws when not found`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(clientNoteRepository.deleteByMasterIdAndClientId(masterId, clientId)).thenReturn(0L)

        assertThrows<NotFoundException> {
            service.deleteNote(masterUser, clientId)
        }
    }
}
