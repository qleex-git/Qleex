package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.fixtures.TestIdHelper
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StubClaimServiceTest {

    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var clientMergeService: ClientMergeService
    @Mock lateinit var auditService: AuditService

    private val meterRegistry = SimpleMeterRegistry()
    private val objectMapper = tools.jackson.databind.json.JsonMapper.builder().build()

    private val phone = "+79991234567"
    private val survivorId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")

    private fun service() = StubClaimService(
        userRepository, userAuthIdentityRepository, bookingRepository, clientMergeService,
        auditService, objectMapper, meterRegistry,
    )

    private fun stub(id: UUID, name: String? = "Аня") = testUser(id = id, role = Role.CLIENT).apply {
        contactKind = ContactKind.STUB
        stubPhoneE164 = phone
        this.name = name
    }

    private fun ownedIdentity(survivor: User) = UserAuthIdentity(
        user = survivor, provider = AuthProvider.PHONE, providerUserId = phone,
        verified = true, accountContext = AccountContext.CLIENT,
    )

    @Test
    fun `findClaimablePreview returns first name and non-cancelled booking count`() {
        val s1 = stub(UUID.fromString("00000000-0000-0000-0000-000000000001"), name = "   ") // blank → skipped
        val s2 = stub(UUID.fromString("00000000-0000-0000-0000-000000000002"), name = "Аня")
        whenever(userRepository.findByStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(phone, ContactKind.STUB))
            .thenReturn(listOf(s1, s2))
        whenever(bookingRepository.countByClientIdInAndStatusNot(any(), eq(BookingStatus.CANCELLED))).thenReturn(3L)

        val preview = service().findClaimablePreview(phone)

        assertEquals("Аня", preview?.name)
        assertEquals(3, preview?.bookingCount)
    }

    @Test
    fun `findClaimablePreview returns null when nothing is claimable`() {
        whenever(userRepository.findByStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(phone, ContactKind.STUB))
            .thenReturn(emptyList())

        assertNull(service().findClaimablePreview(phone))
        verify(bookingRepository, never()).countByClientIdInAndStatusNot(any(), any())
    }

    @Test
    fun `claimByPhone merges every matching live stub into the survivor`() {
        val survivor = testUser(id = survivorId, role = Role.CLIENT)
        val s1 = stub(UUID.fromString("00000000-0000-0000-0000-000000000001"))
        val s2 = stub(UUID.fromString("00000000-0000-0000-0000-000000000002"))
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, phone, AccountContext.CLIENT))
            .thenReturn(ownedIdentity(survivor))
        whenever(userRepository.findByStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(phone, ContactKind.STUB))
            .thenReturn(listOf(s1, s2))
        whenever(userRepository.findByIdForUpdate(s1.id!!)).thenReturn(s1)
        whenever(userRepository.findByIdForUpdate(s2.id!!)).thenReturn(s2)
        whenever(clientMergeService.repointAndTombstone(any(), eq(survivor))).thenReturn(1)

        val merged = service().claimByPhone(survivor, phone)

        assertEquals(2, merged)
        verify(clientMergeService).repointAndTombstone(s1, survivor)
        verify(clientMergeService).repointAndTombstone(s2, survivor)
        verify(auditService).log(eq("STUB_CLAIMED_AT_REGISTRATION"), eq(survivorId), eq("USER"), anyOrNull(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        assertEquals(1.0, meterRegistry.counter("clients.stub_claim", "result", "claimed").count())
    }

    @Test
    fun `claimByPhone fails closed when the survivor does not own the phone identity`() {
        val survivor = testUser(id = survivorId, role = Role.CLIENT)
        // identity belongs to a DIFFERENT user
        val other = testUser(id = UUID.fromString("00000000-0000-0000-0000-0000000000bb"), role = Role.CLIENT)
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, phone, AccountContext.CLIENT))
            .thenReturn(ownedIdentity(other))

        val merged = service().claimByPhone(survivor, phone)

        assertEquals(0, merged)
        verify(clientMergeService, never()).repointAndTombstone(any(), any())
        verify(userRepository, never()).findByStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(any(), any())
        assertEquals(1.0, meterRegistry.counter("clients.stub_claim", "result", "rejected").count())
    }

    @Test
    fun `claimByPhone skips a stub that was already merged away under the lock`() {
        val survivor = testUser(id = survivorId, role = Role.CLIENT)
        val s1 = stub(UUID.fromString("00000000-0000-0000-0000-000000000001")).apply {
            mergedIntoUserId = UUID.fromString("00000000-0000-0000-0000-0000000000cc") // raced — merged elsewhere
        }
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, phone, AccountContext.CLIENT))
            .thenReturn(ownedIdentity(survivor))
        whenever(userRepository.findByStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(phone, ContactKind.STUB))
            .thenReturn(listOf(s1))
        whenever(userRepository.findByIdForUpdate(s1.id!!)).thenReturn(s1)

        val merged = service().claimByPhone(survivor, phone)

        assertEquals(0, merged)
        verify(clientMergeService, never()).repointAndTombstone(any(), any())
        verify(auditService, never()).log(eq("STUB_CLAIMED_AT_REGISTRATION"), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
        assertEquals(0.0, meterRegistry.counter("clients.stub_claim", "result", "claimed").count())
    }
}
