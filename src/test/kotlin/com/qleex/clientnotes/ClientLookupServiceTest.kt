package com.qleex.clientnotes

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.deposit.DepositRiskDecision
import com.qleex.deposit.DepositRiskLevel
import com.qleex.deposit.DepositRiskService
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.entity.MasterProfile
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ClientLookupServiceTest {

    @Mock lateinit var masterProfileRepository: com.qleex.masters.repository.MasterProfileRepository
    @Mock lateinit var userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var depositRiskService: DepositRiskService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val phone = "+79991234567"

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)
    private val clientUser = testUser(id = clientId, role = Role.CLIENT).apply { name = "Аня" }
    private val clock = Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC)

    private lateinit var master: MasterProfile
    private lateinit var rateLimiter: ClientLookupRateLimiter
    private lateinit var service: ClientLookupService

    @BeforeEach
    fun setUp() {
        master = MasterTestFixtures.masterProfile(user = masterUser, timezone = "Europe/Moscow", id = masterId).apply {
            platformFeePercent = BigDecimal.ZERO
        }
        rateLimiter = ClientLookupRateLimiter(clock)
        service = ClientLookupService(masterProfileRepository, userAuthIdentityRepository, bookingRepository, auditService, rateLimiter, depositRiskService)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master)
    }

    private fun identity() = UserAuthIdentity(user = clientUser, provider = AuthProvider.PHONE, providerUserId = phone, verified = true)

    private fun completedBooking(): Booking {
        val svc = MasterTestFixtures.masterService(master = master, id = serviceId)
        return Booking(
            client = clientUser, master = master, service = svc,
            startsAt = Instant.parse("2026-05-12T10:00:00Z"),
            endsAt = Instant.parse("2026-05-12T11:00:00Z"),
            status = BookingStatus.COMPLETED,
        )
    }

    @Test
    fun `returns the client for a phone that is already this master's client`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, phone, AccountContext.CLIENT))
            .thenReturn(identity())
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        val booking = completedBooking()
        whenever(bookingRepository.findFirstByMasterIdAndClientIdOrderByStartsAtDesc(masterId, clientId)).thenReturn(booking)
        whenever(bookingRepository.findFirstByMasterIdAndClientIdAndStatusOrderByStartsAtDesc(masterId, clientId, BookingStatus.COMPLETED)).thenReturn(booking)
        whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(clientId, masterId, BookingStatus.COMPLETED)).thenReturn(3L)

        val result = service.lookupByPhone(masterUser, "89991234567") // un-normalised input

        assertEquals(clientId, result!!.clientId)
        assertEquals("Аня", result.name)
        assertEquals("+7***", result.maskedPhone) // never the full number
        assertEquals(serviceId, result.lastServiceId)
        assertEquals(3L, result.completedVisits)
        verify(auditService).log(eq("CLIENT_PHONE_LOOKUP"), eq(masterUserId), eq("MASTER"), eq(masterId.toString()), eq("""{"matched":true}"""), isNull(), isNull(), isNull(), isNull())
    }

    @Test
    fun `surfaces the deposit-risk reliability signal when the feature returns a decision`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, phone, AccountContext.CLIENT))
            .thenReturn(identity())
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(clientId, masterId, BookingStatus.COMPLETED)).thenReturn(0L)
        whenever(depositRiskService.evaluate(eq(clientId), eq(masterId), anyOrNull())).thenReturn(
            DepositRiskDecision(DepositRiskLevel.HIGH, depositRequired = true, recommendedDepositPercent = 50, noShowCount = 2, lateCancelCount = 0),
        )

        val result = service.lookupByPhone(masterUser, phone)!!

        assertEquals(DepositRiskLevel.HIGH, result.reliabilityRisk)
        assertEquals(2, result.noShowCount)
        assertEquals(0, result.lateCancelCount)
        assertEquals(50, result.recommendedDepositPercent)
    }

    @Test
    fun `omits the reliability signal when the feature is off (evaluate returns null)`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, phone, AccountContext.CLIENT))
            .thenReturn(identity())
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(bookingRepository.countByClientIdAndMasterIdAndStatus(clientId, masterId, BookingStatus.COMPLETED)).thenReturn(1L)
        whenever(depositRiskService.evaluate(eq(clientId), eq(masterId), anyOrNull())).thenReturn(null) // flag off

        val result = service.lookupByPhone(masterUser, phone)!!

        assertNull(result.reliabilityRisk)
        assertNull(result.noShowCount)
        assertNull(result.recommendedDepositPercent)
    }

    @Test
    fun `getClientReliability returns the signal for this master's own client`() {
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(depositRiskService.evaluate(eq(clientId), eq(masterId), anyOrNull())).thenReturn(
            DepositRiskDecision(DepositRiskLevel.HIGH, depositRequired = true, recommendedDepositPercent = 50, noShowCount = 2, lateCancelCount = 1),
        )

        val result = service.getClientReliability(masterUser, clientId)!!

        assertEquals(DepositRiskLevel.HIGH, result.reliabilityRisk)
        assertEquals(2, result.noShowCount)
        assertEquals(1, result.lateCancelCount)
        assertEquals(50, result.recommendedDepositPercent)
    }

    @Test
    fun `getClientReliability returns null for a clientId that is NOT this master's client (no leak)`() {
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(false)

        assertNull(service.getClientReliability(masterUser, clientId))
        verify(depositRiskService, never()).evaluate(any(), any(), anyOrNull())
    }

    @Test
    fun `getClientReliability returns null when the deposit-risk feature is off (evaluate returns null)`() {
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(true)
        whenever(depositRiskService.evaluate(eq(clientId), eq(masterId), anyOrNull())).thenReturn(null)

        assertNull(service.getClientReliability(masterUser, clientId))
    }

    @Test
    fun `returns null for a phone with no identity (no oracle)`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(any(), any(), any())).thenReturn(null)

        assertNull(service.lookupByPhone(masterUser, phone))
        verify(auditService).log(eq("CLIENT_PHONE_LOOKUP"), any(), any(), any(), eq("""{"matched":false}"""), isNull(), isNull(), isNull(), isNull())
    }

    @Test
    fun `returns null for a registered user who is NOT this master's client (scoping)`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(AuthProvider.PHONE, phone, AccountContext.CLIENT))
            .thenReturn(identity())
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientId)).thenReturn(false)

        assertNull(service.lookupByPhone(masterUser, phone))
        verify(auditService).log(eq("CLIENT_PHONE_LOOKUP"), any(), any(), any(), eq("""{"matched":false}"""), isNull(), isNull(), isNull(), isNull())
    }

    @Test
    fun `rejects an invalid phone before any lookup`() {
        assertThrows(BusinessRuleException::class.java) {
            service.lookupByPhone(masterUser, "not-a-phone")
        }
        verify(userAuthIdentityRepository, never()).findByProviderAndProviderUserIdAndAccountContext(any(), any(), any())
    }

    @Test
    fun `rate-limits a burst of lookups`() {
        whenever(userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(any(), any(), any())).thenReturn(null)
        repeat(ClientLookupRateLimiter.MAX_PER_WINDOW) { service.lookupByPhone(masterUser, phone) }
        assertThrows(LookupRateLimitedException::class.java) { service.lookupByPhone(masterUser, phone) }
    }

    @Test
    fun `rate limiter blocks once the per-window limit is reached`() {
        repeat(ClientLookupRateLimiter.MAX_PER_WINDOW) { assertTrue(rateLimiter.tryAcquire(masterId)) }
        org.junit.jupiter.api.Assertions.assertFalse(rateLimiter.tryAcquire(masterId))
    }
}
