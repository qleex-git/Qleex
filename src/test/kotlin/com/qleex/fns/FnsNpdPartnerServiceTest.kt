package com.qleex.fns

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.TaxStatus
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.security.ClientIpResolver
import com.qleex.testUser
import com.qleex.users.enums.Role
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FnsNpdPartnerServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var clientIpResolver: ClientIpResolver
    @Mock lateinit var request: HttpServletRequest

    private lateinit var service: FnsNpdPartnerService
    private lateinit var clock: Clock
    private lateinit var properties: FnsNpdProperties

    @BeforeEach
    fun setup() {
        clock = Clock.fixed(Instant.parse("2026-05-10T12:00:00Z"), ZoneOffset.UTC)
        properties = FnsNpdProperties(
            contour = FnsContour.KTIR,
            partnerInn = null,
            certPath = null, // stub mode
        )
        service = FnsNpdPartnerService(
            masterProfileRepository,
            auditService,
            clientIpResolver,
            properties,
            clock,
        )
    }

    private fun npdMaster(): Pair<com.qleex.users.entity.User, MasterProfile> {
        val user = testUser(role = Role.MASTER)
        val profile = MasterTestFixtures.masterProfile(user = user).apply {
            taxStatus = TaxStatus.NPD
            inn = "500100732259"
            taxStatusDeclaredAt = Instant.now(clock)
        }
        return user to profile
    }

    @Test
    fun `startBindIntent happy path — sets PENDING + emits FNS_BIND_REQUESTED`() {
        val (user, profile) = npdMaster()
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.getArgument<MasterProfile>(0) }

        val response = service.startBindIntent(user, request)

        assertEquals(FnsBindStatus.PENDING, response.status)
        assertEquals(FnsBindStatus.PENDING, profile.fnsBindStatus)
        assertNotNull(profile.fnsBindIntentAt)
        assertEquals(false, response.ready) // stub mode

        verify(auditService).log(
            action = eq("FNS_BIND_REQUESTED"),
            actorId = eq(user.id),
            entityType = eq("MasterProfile"),
            entityId = any(),
            metadata = any(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = org.mockito.kotlin.anyOrNull(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
    }

    @Test
    fun `startBindIntent rejects non-NPD master`() {
        val (user, profile) = npdMaster()
        profile.taxStatus = TaxStatus.IP

        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.startBindIntent(user, request)
        }
        assertEquals(true, ex.message?.contains("самозанятого"))
    }

    @Test
    fun `startBindIntent rejects when ИНН missing`() {
        val (user, profile) = npdMaster()
        profile.inn = null

        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.startBindIntent(user, request)
        }
        assertEquals(true, ex.message?.contains("ИНН"))
    }

    @Test
    fun `startBindIntent rejects when already BOUND`() {
        val (user, profile) = npdMaster()
        profile.fnsBindStatus = FnsBindStatus.BOUND
        profile.fnsBoundAt = Instant.now(clock)

        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.startBindIntent(user, request)
        }
        assertEquals(true, ex.message?.contains("уже активно"))
    }

    @Test
    fun `startBindIntent throws NotFoundException when profile missing`() {
        val user = testUser(role = Role.MASTER)
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.startBindIntent(user, request)
        }
    }

    @Test
    fun `status returns NOT_BOUND for fresh master`() {
        val (user, profile) = npdMaster()
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)

        val status = service.status(user)
        assertEquals(FnsBindStatus.NOT_BOUND, status.status)
        assertEquals(false, status.partnerCertConfigured)
        assertNull(status.boundAt)
    }

    @Test
    fun `cancelBind on PENDING reverts to NOT_BOUND`() {
        val (user, profile) = npdMaster()
        profile.fnsBindStatus = FnsBindStatus.PENDING
        profile.fnsBindIntentAt = Instant.now(clock)

        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.getArgument<MasterProfile>(0) }

        service.cancelBind(user, request)

        assertEquals(FnsBindStatus.NOT_BOUND, profile.fnsBindStatus)
        assertNull(profile.fnsBindIntentAt)
        verify(auditService).log(
            action = eq("FNS_BIND_CANCELLED"),
            actorId = eq(user.id),
            entityType = eq("MasterProfile"),
            entityId = any(),
            metadata = any(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = org.mockito.kotlin.anyOrNull(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
    }

    @Test
    fun `cancelBind on BOUND marks REVOKED`() {
        val (user, profile) = npdMaster()
        profile.fnsBindStatus = FnsBindStatus.BOUND
        profile.fnsBoundAt = Instant.now(clock).minusSeconds(86400)

        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.getArgument<MasterProfile>(0) }

        service.cancelBind(user, request)

        assertEquals(FnsBindStatus.REVOKED, profile.fnsBindStatus)
        assertNotNull(profile.fnsRevokedAt)
    }

    @Test
    fun `cancelBind on already-NOT_BOUND is no-op`() {
        val (user, profile) = npdMaster()
        profile.fnsBindStatus = FnsBindStatus.NOT_BOUND

        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)

        val result = service.cancelBind(user, request)
        assertEquals(FnsBindStatus.NOT_BOUND, result.status)
        verify(masterProfileRepository, org.mockito.Mockito.never()).save(any<MasterProfile>())
    }
}
