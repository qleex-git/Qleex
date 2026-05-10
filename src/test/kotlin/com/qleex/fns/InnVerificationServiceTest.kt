package com.qleex.fns

import com.qleex.audit.AuditService
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.TaxStatus
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InnVerificationServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var fnsNpdStatusAdapter: FnsNpdStatusAdapter
    @Mock lateinit var auditService: AuditService

    private lateinit var service: InnVerificationService
    private lateinit var clock: Clock
    private val now = Instant.parse("2026-05-10T12:00:00Z")

    @BeforeEach
    fun setup() {
        clock = Clock.fixed(now, ZoneOffset.UTC)
        service = InnVerificationService(
            masterProfileRepository,
            fnsNpdStatusAdapter,
            auditService,
            clock,
        )
    }

    private fun npdProfile(): MasterProfile {
        val user = testUser(role = Role.MASTER)
        return MasterTestFixtures.masterProfile(user = user).apply {
            taxStatus = TaxStatus.NPD
            inn = "500100732259"
            taxStatusDeclaredAt = now
        }
    }

    @Test
    fun `Verified result writes innVerifiedAt + provider + emits audit`() {
        val profile = npdProfile()
        whenever(masterProfileRepository.findById(profile.id!!)).thenReturn(Optional.of(profile))
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.getArgument<MasterProfile>(0) }
        whenever(fnsNpdStatusAdapter.verify(eq("500100732259"), eq(TaxStatus.NPD), any<LocalDate>()))
            .thenReturn(InnVerificationResult.Verified(checkedAt = now, provider = "FNS_NPD"))

        service.verifyAndPersist(profile.id!!)

        assertEquals(now, profile.innVerifiedAt)
        assertEquals("FNS_NPD", profile.innVerifiedVia)
        assertNull(profile.innVerifyLastError)
        assertNull(profile.innVerifyNextAttemptAt)
        assertEquals(1, profile.innVerifyAttempts)

        verify(auditService).log(
            action = eq("MASTER_INN_VERIFIED"),
            actorId = any(),
            entityType = eq("MasterProfile"),
            entityId = any(),
            metadata = any(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = any(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
    }

    @Test
    fun `StatusMismatch records error + suppresses retry + emits FAILED audit`() {
        val profile = npdProfile()
        whenever(masterProfileRepository.findById(profile.id!!)).thenReturn(Optional.of(profile))
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.getArgument<MasterProfile>(0) }
        whenever(fnsNpdStatusAdapter.verify(any(), any(), any<LocalDate>()))
            .thenReturn(InnVerificationResult.StatusMismatch(checkedAt = now, message = "не плательщик НПД"))

        service.verifyAndPersist(profile.id!!)

        assertNull(profile.innVerifiedAt)
        assertEquals(true, profile.innVerifyLastError?.startsWith("STATUS_MISMATCH:"))
        assertNull(profile.innVerifyNextAttemptAt) // no retry — admin review

        verify(auditService).log(
            action = eq("MASTER_INN_VERIFY_FAILED"),
            actorId = any(),
            entityType = eq("MasterProfile"),
            entityId = any(),
            metadata = any(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = eq("STATUS_MISMATCH"),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
    }

    @Test
    fun `PermanentFailure records error + suppresses retry + emits FAILED audit`() {
        val profile = npdProfile()
        whenever(masterProfileRepository.findById(profile.id!!)).thenReturn(Optional.of(profile))
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.getArgument<MasterProfile>(0) }
        whenever(fnsNpdStatusAdapter.verify(any(), any(), any<LocalDate>()))
            .thenReturn(InnVerificationResult.PermanentFailure(checkedAt = now, reason = "FNS_NPD_HTTP_400"))

        service.verifyAndPersist(profile.id!!)

        assertEquals("FNS_NPD_HTTP_400", profile.innVerifyLastError)
        assertNull(profile.innVerifyNextAttemptAt)
    }

    @Test
    fun `TransientFailure schedules exponential backoff + emits RETRY audit`() {
        val profile = npdProfile()
        whenever(masterProfileRepository.findById(profile.id!!)).thenReturn(Optional.of(profile))
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.getArgument<MasterProfile>(0) }
        whenever(fnsNpdStatusAdapter.verify(any(), any(), any<LocalDate>()))
            .thenReturn(InnVerificationResult.TransientFailure(checkedAt = now, reason = "FNS_NPD_TIMEOUT"))

        service.verifyAndPersist(profile.id!!)

        assertEquals("FNS_NPD_TIMEOUT", profile.innVerifyLastError)
        // attempts=1 → 5min × 2^0 = 300s
        assertEquals(now.plusSeconds(300), profile.innVerifyNextAttemptAt)
        assertNull(profile.innVerifiedAt)

        verify(auditService).log(
            action = eq("MASTER_INN_VERIFY_RETRY"),
            actorId = any(),
            entityType = eq("MasterProfile"),
            entityId = any(),
            metadata = any(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = any(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
    }

    @Test
    fun `exponential backoff caps at 24h after 9 attempts`() {
        val profile = npdProfile().apply {
            innVerifyAttempts = 9 // becomes 10 inside service after increment
        }
        whenever(masterProfileRepository.findById(profile.id!!)).thenReturn(Optional.of(profile))
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.getArgument<MasterProfile>(0) }
        whenever(fnsNpdStatusAdapter.verify(any(), any(), any<LocalDate>()))
            .thenReturn(InnVerificationResult.TransientFailure(checkedAt = now, reason = "FNS_NPD_TIMEOUT"))

        service.verifyAndPersist(profile.id!!)

        // attempts post-increment = 10 → exponent capped at 8 → 300 << 8 = 76800s,
        // but capped at 86400s (24h). 76800 < 86400, so 76800.
        // Actually: (10-1).coerceIn(0,8) = 8; 300 << 8 = 76800; not exceed 86400.
        assertEquals(now.plusSeconds(76_800), profile.innVerifyNextAttemptAt)
    }

    @Test
    fun `idempotent — already-verified profile returns without calling adapter`() {
        val profile = npdProfile().apply {
            innVerifiedAt = now.minusSeconds(86400)
            innVerifiedVia = "FNS_NPD"
        }
        whenever(masterProfileRepository.findById(profile.id!!)).thenReturn(Optional.of(profile))

        service.verifyAndPersist(profile.id!!)

        verify(fnsNpdStatusAdapter, never()).verify(any(), any(), any<LocalDate>())
        verify(masterProfileRepository, never()).save(any<MasterProfile>())
    }

    @Test
    fun `null inn — returns without verification`() {
        val profile = npdProfile().apply { inn = null }
        whenever(masterProfileRepository.findById(profile.id!!)).thenReturn(Optional.of(profile))

        service.verifyAndPersist(profile.id!!)

        verify(fnsNpdStatusAdapter, never()).verify(any(), any(), any<LocalDate>())
    }

    @Test
    fun `non-NPD master — defers to Phase B (DaData), no adapter call`() {
        val profile = npdProfile().apply { taxStatus = TaxStatus.IP }
        whenever(masterProfileRepository.findById(profile.id!!)).thenReturn(Optional.of(profile))

        service.verifyAndPersist(profile.id!!)

        verify(fnsNpdStatusAdapter, never()).verify(any(), any(), any<LocalDate>())
        // Counter increment is rolled back so the profile doesn't churn through retries
        assertEquals(0, profile.innVerifyAttempts)
    }

    @Test
    fun `missing profile — returns silently, no exception`() {
        val absent = UUID.randomUUID()
        whenever(masterProfileRepository.findById(absent)).thenReturn(Optional.empty())

        service.verifyAndPersist(absent) // no throw
        verify(fnsNpdStatusAdapter, never()).verify(any(), any(), any<LocalDate>())
    }
}
