package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.testUser
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClientContactServiceTest {

    @Mock lateinit var userRepository: com.qleex.users.repository.UserRepository
    @Mock lateinit var userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository
    @Mock lateinit var masterProfileRepository: com.qleex.masters.repository.MasterProfileRepository
    @Mock lateinit var bookingRepository: com.qleex.bookings.repository.BookingRepository
    @Mock lateinit var auditService: AuditService
    private val objectMapper = tools.jackson.databind.json.JsonMapper.builder().build()

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val stubId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private lateinit var service: ClientContactService

    @BeforeEach
    fun setUp() {
        val master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
        service = ClientContactService(userRepository, userAuthIdentityRepository, masterProfileRepository, bookingRepository, auditService, objectMapper)
    }

    private fun stub() = testUser(id = stubId, role = Role.CLIENT).apply {
        contactKind = ContactKind.STUB
        createdByMasterId = masterId
        stubPhoneE164 = "+70000000000"
    }

    @Test
    fun `addPhone promotes a free-phone stub to REGISTERED with a PHONE identity`() {
        val s = stub()
        whenever(userRepository.findById(stubId)).thenReturn(Optional.of(s))
        whenever(
            userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(eq(AuthProvider.PHONE), eq("+79991234567"), any()),
        ).thenReturn(null)

        service.addPhone(masterUser, stubId, "89991234567")

        assertEquals(ContactKind.REGISTERED, s.contactKind)
        assertNull(s.stubPhoneE164)
        verify(userAuthIdentityRepository).save(
            argThat<UserAuthIdentity> { provider == AuthProvider.PHONE && providerUserId == "+79991234567" && !verified && user === s },
        )
        verify(userRepository).save(s)
    }

    @Test
    fun `addPhone rejects with CLIENT_PHONE_TAKEN + discloses id when the phone is another OF THIS MASTER'S clients`() {
        val s = stub()
        // `other` is another client THIS master created → a merge is possible → the id is disclosed.
        val other = testUser(id = UUID.fromString("0000000a-0000-0000-0000-000000000000"), role = Role.CLIENT)
            .apply { createdByMasterId = masterId }
        whenever(userRepository.findById(stubId)).thenReturn(Optional.of(s))
        whenever(
            userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(eq(AuthProvider.PHONE), eq("+79991234567"), any()),
        ).thenReturn(UserAuthIdentity(user = other, provider = AuthProvider.PHONE, providerUserId = "+79991234567"))

        val ex = assertThrows(BusinessRuleException::class.java) { service.addPhone(masterUser, stubId, "+79991234567") }
        assertEquals(ErrorCode.CLIENT_PHONE_TAKEN, ex.errorCode)
        assertEquals(other.id.toString(), ex.details?.get("existingClientId"))
        verify(userAuthIdentityRepository, never()).save(any())
        assertEquals(ContactKind.STUB, s.contactKind) // unchanged
    }

    @Test
    fun `addPhone WITHHOLDS existingClientId when the phone belongs to a stranger (no enumeration leak)`() {
        val s = stub()
        // A global user the master has never served (no createdByMasterId, no booking) → no merge
        // possible → the id must NOT be leaked (152-ФЗ minimisation / anti-enumeration).
        val stranger = testUser(id = UUID.fromString("0000000b-0000-0000-0000-000000000000"), role = Role.CLIENT)
        whenever(userRepository.findById(stubId)).thenReturn(Optional.of(s))
        whenever(
            userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(eq(AuthProvider.PHONE), eq("+79991234567"), any()),
        ).thenReturn(UserAuthIdentity(user = stranger, provider = AuthProvider.PHONE, providerUserId = "+79991234567"))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, stranger.id!!)).thenReturn(false)

        val ex = assertThrows(BusinessRuleException::class.java) { service.addPhone(masterUser, stubId, "+79991234567") }
        assertEquals(ErrorCode.CLIENT_PHONE_TAKEN, ex.errorCode)
        assertNull(ex.details) // no existingClientId disclosed for a stranger
        verify(userAuthIdentityRepository, never()).save(any())
    }

    @Test
    fun `addPhone rejects a client that is not a stub`() {
        val registered = testUser(id = stubId, role = Role.CLIENT).apply { contactKind = ContactKind.REGISTERED }
        whenever(userRepository.findById(stubId)).thenReturn(Optional.of(registered))
        assertThrows(NotFoundException::class.java) { service.addPhone(masterUser, stubId, "+79991234567") }
        verify(userAuthIdentityRepository, never()).save(any())
    }

    @Test
    fun `addPhone rejects a stub created by another master`() {
        val foreign = testUser(id = stubId, role = Role.CLIENT).apply {
            contactKind = ContactKind.STUB
            createdByMasterId = UUID.fromString("0000ffff-0000-0000-0000-000000000000")
        }
        whenever(userRepository.findById(stubId)).thenReturn(Optional.of(foreign))
        assertThrows(NotFoundException::class.java) { service.addPhone(masterUser, stubId, "+79991234567") }
        verify(userAuthIdentityRepository, never()).save(any())
    }
}
