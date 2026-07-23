package com.qleex.clientnotes

import com.qleex.bookings.repository.BookingRepository
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.clientnotes.entity.ClientBlock
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class ClientBlockServiceTest {

    @Mock lateinit var clientBlockRepository: ClientBlockRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var bookingRepository: BookingRepository

    @Mock lateinit var userRepository: UserRepository

    private lateinit var service: ClientBlockService

    private val ownerId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000301")

    private fun owner() = testUser(id = ownerId, role = Role.MASTER)
    private fun master() = MasterTestFixtures.masterProfile(user = owner(), id = masterId)

    @BeforeEach
    fun setUp() {
        service = ClientBlockService(clientBlockRepository, masterProfileRepository, bookingRepository, userRepository)
    }

    @Test
    fun `block refuses a user who is not one of the master's clients`() {
        whenever(masterProfileRepository.findByUserId(ownerId)).thenReturn(master())
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(false)

        assertThrows(BusinessRuleException::class.java) {
            service.block(owner(), clientId, "частые неявки")
        }
        verify(clientBlockRepository, never()).save(any())
    }

    @Test
    fun `block creates a new block for a real client`() {
        whenever(masterProfileRepository.findByUserId(ownerId)).thenReturn(master())
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(clientBlockRepository.findByMasterIdAndClientId(masterId, clientId)).thenReturn(null)
        whenever(userRepository.getReferenceById(clientId)).thenReturn(testUser(id = clientId, role = Role.CLIENT))
        whenever(clientBlockRepository.save(any<ClientBlock>())).thenAnswer { it.getArgument<ClientBlock>(0) }

        val result = service.block(owner(), clientId, "  частые неявки  ")

        assertEquals(clientId, result.clientId)
        assertEquals("частые неявки", result.reason) // trimmed
    }

    @Test
    fun `block is idempotent — re-block updates the reason instead of duplicating`() {
        val existing = ClientBlock(master = master(), client = testUser(id = clientId, role = Role.CLIENT), reason = "старая")
        whenever(masterProfileRepository.findByUserId(ownerId)).thenReturn(master())
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(clientBlockRepository.findByMasterIdAndClientId(masterId, clientId)).thenReturn(existing)
        whenever(clientBlockRepository.save(any<ClientBlock>())).thenAnswer { it.getArgument<ClientBlock>(0) }

        val result = service.block(owner(), clientId, "новая причина")

        assertEquals("новая причина", result.reason)
        assertEquals("новая причина", existing.reason)
        verify(userRepository, never()).getReferenceById(any<UUID>())
    }

    @Test
    fun `unblock delegates to the repository for the owner's master`() {
        whenever(masterProfileRepository.findByUserId(ownerId)).thenReturn(master())

        service.unblock(owner(), clientId)

        verify(clientBlockRepository).deleteByMasterIdAndClientId(masterId, clientId)
    }

    @Test
    fun `listBlocked throws NotFound when the owner has no master profile`() {
        whenever(masterProfileRepository.findByUserId(ownerId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) { service.listBlocked(owner()) }
    }
}
