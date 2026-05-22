package com.qleex.consent

import com.qleex.consent.dto.UpdateConsentDto
import com.qleex.consent.entity.ConsentAuditEntry
import com.qleex.consent.entity.ConsentPreferences
import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.consent.enums.ConsentDecision
import com.qleex.consent.enums.ConsentPreset
import com.qleex.consent.repository.ConsentAuditLogRepository
import com.qleex.consent.repository.ConsentPreferencesRepository
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.cache.CacheManager
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class ConsentServiceTest {

    private val consentRepo: ConsentPreferencesRepository = mock()
    private val auditRepo: ConsentAuditLogRepository = mock()
    private val meterRegistry: MeterRegistry = SimpleMeterRegistry()
    private val cacheManager: CacheManager = mock()
    private val consentProperties = ConsentProperties(enabled = true, policyVersion = 1, enforceOnAnalytics = false)
    private val clock: Clock = Clock.fixed(Instant.parse("2026-05-07T12:00:00Z"), ZoneOffset.UTC)

    private lateinit var service: ConsentService

    private val deviceId = "test-device-123"
    private val userId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        service = ConsentService(consentRepo, auditRepo, consentProperties, meterRegistry, cacheManager, clock)
        whenever(consentRepo.save(any<ConsentPreferences>())).thenAnswer { it.arguments[0] }
        whenever(auditRepo.save(any<ConsentAuditEntry>())).thenAnswer { it.arguments[0] }
    }

    @Test
    fun `getPreferences returns user consent when user found`() {
        val entity = ConsentPreferences(deviceId = deviceId, userId = userId).apply {
            functional = ConsentDecision.GRANTED
            analytics = ConsentDecision.GRANTED
            analyticsMode = AnalyticsConsentMode.FULL
            marketing = ConsentDecision.DENIED
            consentVersion = 1
        }
        whenever(consentRepo.findCanonicalByUserId(userId)).thenReturn(entity)

        val result = service.getPreferences(deviceId, userId)

        assertEquals(ConsentDecision.GRANTED, result.functional)
        assertEquals(AnalyticsConsentMode.FULL, result.analyticsMode)
        assertEquals(false, result.isOutdated)
    }

    @Test
    fun `getPreferences returns device consent when no user found`() {
        val entity = ConsentPreferences(deviceId = deviceId).apply {
            marketing = ConsentDecision.GRANTED
            consentVersion = 1
        }
        whenever(consentRepo.findCanonicalByUserId(userId)).thenReturn(null)
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(entity)

        val result = service.getPreferences(deviceId, userId)

        assertEquals(ConsentDecision.GRANTED, result.marketing)
    }

    @Test
    fun `getPreferences returns undecided when neither found`() {
        whenever(consentRepo.findCanonicalByUserId(userId)).thenReturn(null)
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(null)

        val result = service.getPreferences(deviceId, userId)

        assertEquals(ConsentDecision.UNDECIDED, result.functional)
        assertEquals(ConsentDecision.UNDECIDED, result.analytics)
        assertEquals(AnalyticsConsentMode.OFF, result.analyticsMode)
        assertEquals(ConsentDecision.UNDECIDED, result.marketing)
        assertTrue(result.isOutdated)
    }

    @Test
    fun `updatePreferences creates new record if not exists`() {
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(null)

        val dto = UpdateConsentDto(functional = ConsentDecision.GRANTED)
        val result = service.updatePreferences(deviceId, null, dto, null, null)

        assertEquals(ConsentDecision.GRANTED, result.functional)
        assertEquals(1, result.consentVersion)
    }

    @Test
    fun `updatePreferences partial update only changes specified fields`() {
        val entity = ConsentPreferences(deviceId = deviceId).apply {
            functional = ConsentDecision.GRANTED
            marketing = ConsentDecision.DENIED
            consentVersion = 1
        }
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(entity)

        val dto = UpdateConsentDto(marketing = ConsentDecision.GRANTED)
        service.updatePreferences(deviceId, null, dto, null, null)

        assertEquals(ConsentDecision.GRANTED, entity.functional) // unchanged
        assertEquals(ConsentDecision.GRANTED, entity.marketing) // changed
    }

    @Test
    fun `updatePreferences writes audit entry per changed category`() {
        val entity = ConsentPreferences(deviceId = deviceId).apply { consentVersion = 1 }
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(entity)

        val dto = UpdateConsentDto(
            functional = ConsentDecision.GRANTED,
            marketing = ConsentDecision.DENIED,
        )
        service.updatePreferences(deviceId, null, dto, "127.0.0.1", "TestUA")

        val captor = argumentCaptor<ConsentAuditEntry>()
        // functional UNDECIDED→GRANTED and marketing UNDECIDED→DENIED = 2 audit entries
        verify(auditRepo, org.mockito.kotlin.atLeast(2)).save(captor.capture())
        assertEquals(2, captor.allValues.size)
    }

    @Test
    fun `updatePreferences mode-only update when analytics GRANTED is allowed`() {
        val entity = ConsentPreferences(deviceId = deviceId).apply {
            analytics = ConsentDecision.GRANTED
            analyticsMode = AnalyticsConsentMode.FULL
            consentVersion = 1
        }
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(entity)

        val dto = UpdateConsentDto(analyticsMode = AnalyticsConsentMode.REDUCED)
        service.updatePreferences(deviceId, null, dto, null, null)

        assertEquals(AnalyticsConsentMode.REDUCED, entity.analyticsMode)
    }

    @Test
    fun `updatePreferences mode-only update when analytics not GRANTED normalizes to OFF`() {
        val entity = ConsentPreferences(deviceId = deviceId).apply {
            analytics = ConsentDecision.DENIED
            consentVersion = 1
        }
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(entity)

        val dto = UpdateConsentDto(analyticsMode = AnalyticsConsentMode.FULL)
        service.updatePreferences(deviceId, null, dto, null, null)

        assertEquals(AnalyticsConsentMode.OFF, entity.analyticsMode)
    }

    @Test
    fun `applyPreset translates ACCEPT_ALL correctly`() {
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(null)

        val result = service.applyPreset(deviceId, null, ConsentPreset.ACCEPT_ALL, null, null)

        assertEquals(ConsentDecision.GRANTED, result.functional)
        assertEquals(ConsentDecision.GRANTED, result.analytics)
        assertEquals(AnalyticsConsentMode.FULL, result.analyticsMode)
        assertEquals(ConsentDecision.GRANTED, result.marketing)
    }

    @Test
    fun `mergeOnLogin case A user consent exists - user wins`() {
        val userConsent = ConsentPreferences(deviceId = deviceId, userId = userId).apply {
            functional = ConsentDecision.GRANTED
            consentVersion = 1
        }
        val deviceConsent = ConsentPreferences(deviceId = deviceId).apply {
            functional = ConsentDecision.DENIED
            consentVersion = 1
        }
        whenever(consentRepo.findCanonicalByUserId(userId)).thenReturn(userConsent)
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(deviceConsent)

        service.doMerge(deviceId, userId)

        assertEquals(ConsentDecision.GRANTED, userConsent.functional) // unchanged
        val counter = meterRegistry.counter("consent.merge.user_wins")
        assertEquals(1.0, counter.count())
    }

    @Test
    fun `mergeOnLogin case B no user consent - copies device consent`() {
        whenever(consentRepo.findCanonicalByUserId(userId)).thenReturn(null)
        val deviceConsent = ConsentPreferences(deviceId = deviceId).apply {
            functional = ConsentDecision.GRANTED
            analytics = ConsentDecision.GRANTED
            analyticsMode = AnalyticsConsentMode.REDUCED
            marketing = ConsentDecision.DENIED
            consentVersion = 1
        }
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(deviceConsent)

        service.doMerge(deviceId, userId)

        val captor = argumentCaptor<ConsentPreferences>()
        verify(consentRepo).save(captor.capture())
        val saved = captor.allValues.first { it.userId == userId }
        assertEquals(ConsentDecision.GRANTED, saved.functional)
        assertEquals(AnalyticsConsentMode.REDUCED, saved.analyticsMode)
        val counter = meterRegistry.counter("consent.merge.from_device")
        assertEquals(1.0, counter.count())
    }

    @Test
    fun `mergeOnLogin case C neither exists - no action`() {
        whenever(consentRepo.findCanonicalByUserId(userId)).thenReturn(null)
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(null)

        service.doMerge(deviceId, userId)

        verify(consentRepo, never()).save(any<ConsentPreferences>())
        verify(auditRepo, never()).save(any<ConsentAuditEntry>())
    }

    @Test
    fun `mergeOnLogin genuine failure (non-race) logs error and increments consent_merge_error counter`() {
        // B7 / M7 — RuntimeException is NOT a DataIntegrityViolationException,
        // so it routes to the .error branch (page on-call), not .race
        // (expected concurrent-login arbitration).
        whenever(consentRepo.findCanonicalByUserId(userId)).thenThrow(RuntimeException("DB error"))

        // Should not throw (fire-and-forget)
        service.mergeOnLogin(deviceId, userId)

        val errorCounter = meterRegistry.counter("consent.merge.error")
        val raceCounter = meterRegistry.find("consent.merge.race").counter()
        assertEquals(1.0, errorCounter.count())
        // Race counter stays untouched (or absent) — genuine errors must not
        // be misclassified as benign races. 152-ФЗ requires page-out on DB
        // outages so consent loss surfaces fast.
        assertEquals(null, raceCounter)
    }

    @Test
    fun `mergeOnLogin DataIntegrityViolation routes to consent_merge_race counter`() {
        // B7 / M7 — concurrent login flows for the same device hit the unique
        // constraint; the second one's race-loss should NOT page on-call.
        whenever(consentRepo.findCanonicalByUserId(userId))
            .thenThrow(org.springframework.dao.DataIntegrityViolationException("duplicate key"))

        service.mergeOnLogin(deviceId, userId)

        val raceCounter = meterRegistry.counter("consent.merge.race")
        val errorCounter = meterRegistry.find("consent.merge.error").counter()
        assertEquals(1.0, raceCounter.count())
        assertEquals(null, errorCounter)
    }

    @Test
    fun `getEffectiveAnalyticsMode returns OFF when no consent found`() {
        whenever(consentRepo.findCanonicalByUserId(userId)).thenReturn(null)
        whenever(consentRepo.findAnonymousByDeviceId(deviceId)).thenReturn(null)

        val mode = service.getEffectiveAnalyticsMode(userId, deviceId)

        assertEquals(AnalyticsConsentMode.OFF, mode)
    }
}
