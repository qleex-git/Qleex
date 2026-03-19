package com.qleex.clientnotes

import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.dto.CreateTagDto
import com.qleex.clientnotes.dto.UpdateTagDto
import com.qleex.clientnotes.entity.ClientTagAssignment
import com.qleex.clientnotes.entity.MasterTag
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.util.*

@ExtendWith(MockitoExtension::class)
class MasterTagServiceTest {

    @Mock lateinit var masterTagRepository: MasterTagRepository
    @Mock lateinit var clientTagAssignmentRepository: ClientTagAssignmentRepository
    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var userRepository: UserRepository

    private lateinit var service: MasterTagService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val tagId = UUID.fromString("00000000-0000-0000-0000-000000000050")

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
        service = MasterTagService(
            masterTagRepository, clientTagAssignmentRepository,
            masterProfileRepository, bookingRepository, userRepository,
        )
    }

    @Test
    fun `createTag creates successfully`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(masterTagRepository.countByMasterId(masterId)).thenReturn(0L)
        whenever(masterTagRepository.existsByMasterIdAndName(masterId, "VIP")).thenReturn(false)
        whenever(masterTagRepository.findAllByMasterIdOrderBySortOrder(masterId)).thenReturn(emptyList())
        whenever(masterTagRepository.save(any<MasterTag>())).thenAnswer {
            val tag = it.arguments[0] as MasterTag
            setId(tag, tagId)
            tag
        }

        val result = service.createTag(masterUser, CreateTagDto(name = "VIP", color = "#FF0000"))

        assertEquals("VIP", result.name)
        assertEquals("#FF0000", result.color)
    }

    @Test
    fun `createTag rejects duplicate name`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(masterTagRepository.countByMasterId(masterId)).thenReturn(0L)
        whenever(masterTagRepository.existsByMasterIdAndName(masterId, "VIP")).thenReturn(true)

        assertThrows<BusinessRuleException> {
            service.createTag(masterUser, CreateTagDto(name = "VIP"))
        }
    }

    @Test
    fun `createTag rejects when limit reached`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(masterTagRepository.countByMasterId(masterId)).thenReturn(50L)

        assertThrows<BusinessRuleException> {
            service.createTag(masterUser, CreateTagDto(name = "New Tag"))
        }
    }

    @Test
    fun `getTags returns ordered list`() {
        val master = testMasterProfile()
        val tag1 = MasterTag(master = master, name = "VIP", color = "#FF0000", sortOrder = 0)
        setId(tag1, tagId)
        val tag2Id = UUID.fromString("00000000-0000-0000-0000-000000000051")
        val tag2 = MasterTag(master = master, name = "Allergy", color = "#FFFF00", sortOrder = 1)
        setId(tag2, tag2Id)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(masterTagRepository.findAllByMasterIdOrderBySortOrder(masterId)).thenReturn(listOf(tag1, tag2))

        val result = service.getTags(masterUser)

        assertEquals(2, result.size)
        assertEquals("VIP", result[0].name)
        assertEquals("Allergy", result[1].name)
    }

    @Test
    fun `deleteTag cascades to assignments`() {
        val master = testMasterProfile()
        val tag = MasterTag(master = master, name = "VIP")
        setId(tag, tagId)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(masterTagRepository.findByIdAndMasterId(tagId, masterId)).thenReturn(tag)

        service.deleteTag(masterUser, tagId)

        verify(masterTagRepository).delete(tag)
    }

    @Test
    fun `assignTag creates assignment`() {
        val master = testMasterProfile()
        val tag = MasterTag(master = master, name = "VIP")
        setId(tag, tagId)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(clientUser))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(masterTagRepository.findByIdAndMasterId(tagId, masterId)).thenReturn(tag)
        whenever(clientTagAssignmentRepository.countByMasterIdAndClientId(masterId, clientId)).thenReturn(0L)
        whenever(clientTagAssignmentRepository.findAllByMasterIdAndClientId(masterId, clientId)).thenReturn(emptyList())
        whenever(clientTagAssignmentRepository.save(any<ClientTagAssignment>())).thenAnswer { it.arguments[0] }

        val result = service.assignTag(masterUser, clientId, tagId)

        assertEquals("VIP", result.name)
        verify(clientTagAssignmentRepository).save(any<ClientTagAssignment>())
    }

    @Test
    fun `assignTag rejects when limit reached`() {
        val master = testMasterProfile()
        val tag = MasterTag(master = master, name = "VIP")
        setId(tag, tagId)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(clientUser))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(masterTagRepository.findByIdAndMasterId(tagId, masterId)).thenReturn(tag)
        whenever(clientTagAssignmentRepository.countByMasterIdAndClientId(masterId, clientId)).thenReturn(10L)

        assertThrows<BusinessRuleException> {
            service.assignTag(masterUser, clientId, tagId)
        }
    }

    @Test
    fun `removeTag deletes assignment`() {
        val master = testMasterProfile()
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        whenever(clientTagAssignmentRepository.deleteByMasterIdAndClientIdAndTagId(masterId, clientId, tagId)).thenReturn(1L)

        service.removeTag(masterUser, clientId, tagId)

        verify(clientTagAssignmentRepository).deleteByMasterIdAndClientIdAndTagId(masterId, clientId, tagId)
    }
}
