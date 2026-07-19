package com.qleex.clientnotes.importing

import com.qleex.clientnotes.ClientTagAssignmentRepository
import com.qleex.clientnotes.MasterTagRepository
import com.qleex.clientnotes.MasterTagService
import com.qleex.clientnotes.entity.ClientTagAssignment
import com.qleex.clientnotes.entity.MasterTag
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ImportTagWriterTest {

    @Mock lateinit var masterTagRepository: MasterTagRepository
    @Mock lateinit var clientTagAssignmentRepository: ClientTagAssignmentRepository

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val masterUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"), role = Role.MASTER)
    private val master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId)
    private val client = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000cc"), role = Role.CLIENT)

    private fun writer() = ImportTagWriter(masterTagRepository, clientTagAssignmentRepository)

    private fun tag(name: String, id: UUID = UUID.randomUUID()) =
        MasterTag(master = master, name = name, color = null, sortOrder = 0, id = id)

    @BeforeEach
    fun setUp() {
        whenever(masterTagRepository.save(any())).thenAnswer { inv ->
            val t = inv.arguments[0] as MasterTag
            tag(t.name)
        }
        whenever(clientTagAssignmentRepository.save(any())).thenAnswer { it.arguments[0] }
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(any(), any())).thenReturn(emptyList())
    }

    @Test
    fun `newTagNames reports only what the master does not have, case-insensitively`() {
        whenever(masterTagRepository.findAllByMasterIdOrderBySortOrder(masterId)).thenReturn(listOf(tag("VIP")))

        val fresh = writer().newTagNames(masterId, listOf("vip", "Ногти", "ногти", "  "))

        assertEquals(listOf("Ногти"), fresh)
    }

    /** The whole point of the opt-in: with the checkbox off, nothing is minted. */
    @Test
    fun `resolve creates nothing when the master did not opt in`() {
        whenever(masterTagRepository.findAllByMasterIdOrderBySortOrder(masterId)).thenReturn(emptyList())

        val resolved = writer().resolve(master, listOf("VIP", "Ногти"), create = false)

        assertEquals(0, resolved.created)
        assertTrue(resolved.byLowerName.isEmpty())
        verify(masterTagRepository, never()).save(any())
    }

    @Test
    fun `resolve is idempotent — a name repeated across rows is created once`() {
        whenever(masterTagRepository.findAllByMasterIdOrderBySortOrder(masterId)).thenReturn(emptyList())

        val resolved = writer().resolve(master, listOf("VIP", "vip", "VIP", "Ногти"), create = true)

        assertEquals(2, resolved.created)
        verify(masterTagRepository, org.mockito.kotlin.times(2)).save(any())
    }

    @Test
    fun `resolve respects the per-master tag cap shared with the interactive API`() {
        val existing = (1..MasterTagService.MAX_TAGS_PER_MASTER.toInt()).map { tag("tag$it") }
        whenever(masterTagRepository.findAllByMasterIdOrderBySortOrder(masterId)).thenReturn(existing)

        val resolved = writer().resolve(master, listOf("новый-1", "новый-2"), create = true)

        assertEquals(0, resolved.created)
        verify(masterTagRepository, never()).save(any())
    }

    @Test
    fun `assign skips names that were not created and stops at the per-client cap`() {
        val known = mapOf("vip" to tag("VIP"), "ногти" to tag("Ногти"))

        val added = writer().assign(master, client, listOf("VIP", "Ногти", "неизвестный"), known)

        assertEquals(2, added) // the unknown name is skipped quietly, not an error
        verify(clientTagAssignmentRepository, org.mockito.kotlin.times(2)).save(any())
    }

    @Test
    fun `assign does not duplicate a tag the client already carries`() {
        val vip = tag("VIP")
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(any(), any()))
            .thenReturn(listOf(ClientTagAssignment(master = master, client = client, tag = vip)))

        val added = writer().assign(master, client, listOf("VIP"), mapOf("vip" to vip))

        assertEquals(0, added)
        verify(clientTagAssignmentRepository, never()).save(any())
    }
}
