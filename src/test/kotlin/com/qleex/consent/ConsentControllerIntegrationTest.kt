package com.qleex.consent

import com.qleex.consent.dto.BulkConsentDto
import com.qleex.consent.dto.UpdateConsentDto
import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.consent.enums.ConsentDecision
import com.qleex.consent.enums.ConsentPreset
import com.qleex.consent.repository.ConsentAuditLogRepository
import com.qleex.consent.repository.ConsentPreferencesRepository
import com.qleex.integration.AbstractIntegrationTest
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

class ConsentControllerIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var consentService: ConsentService

    @Autowired
    lateinit var consentRepo: ConsentPreferencesRepository

    @Autowired
    lateinit var auditRepo: ConsentAuditLogRepository

    private val testDeviceId = "test-device-integration"

    @Test
    fun `getPreferences without header returns undecided and does not create row`() {
        val result = consentService.getPreferences(null, null)

        assertEquals(ConsentDecision.UNDECIDED, result.functional)
        assertEquals(ConsentDecision.UNDECIDED, result.analytics)
        assertEquals(AnalyticsConsentMode.OFF, result.analyticsMode)
        assertEquals(ConsentDecision.UNDECIDED, result.marketing)
        assertTrue(result.isOutdated)

        val rows = consentRepo.findAll()
        assertTrue(rows.isEmpty())
    }

    @Test
    fun `getPreferences with deviceId returns undecided for new device`() {
        val result = consentService.getPreferences(testDeviceId, null)

        assertEquals(ConsentDecision.UNDECIDED, result.functional)
        assertTrue(consentRepo.findAll().isEmpty())
    }

    @Test
    fun `updatePreferences creates consent for anonymous device`() {
        val dto = UpdateConsentDto(
            functional = ConsentDecision.GRANTED,
            analytics = ConsentDecision.GRANTED,
            analyticsMode = AnalyticsConsentMode.FULL,
            marketing = ConsentDecision.DENIED,
        )
        val result = consentService.updatePreferences(testDeviceId, null, dto, "127.0.0.1", "TestUA")

        assertEquals(ConsentDecision.GRANTED, result.functional)
        assertEquals(ConsentDecision.GRANTED, result.analytics)
        assertEquals(AnalyticsConsentMode.FULL, result.analyticsMode)
        assertEquals(ConsentDecision.DENIED, result.marketing)
        assertEquals(1, result.currentPolicyVersion)
        assertEquals(false, result.isOutdated)

        val saved = consentRepo.findAnonymousByDeviceId(testDeviceId)
        assertNotNull(saved)
        assertNull(saved!!.userId)

        val audits = auditRepo.findAll()
        assertTrue(audits.isNotEmpty())
    }

    @Test
    fun `applyPreset ACCEPT_ALL sets all GRANTED`() {
        val result = consentService.applyPreset(testDeviceId, null, ConsentPreset.ACCEPT_ALL, null, null)

        assertEquals(ConsentDecision.GRANTED, result.functional)
        assertEquals(ConsentDecision.GRANTED, result.analytics)
        assertEquals(AnalyticsConsentMode.FULL, result.analyticsMode)
        assertEquals(ConsentDecision.GRANTED, result.marketing)
    }

    @Test
    fun `applyPreset REJECT_NON_ESSENTIAL sets all DENIED`() {
        val result = consentService.applyPreset(testDeviceId, null, ConsentPreset.REJECT_NON_ESSENTIAL, null, null)

        assertEquals(ConsentDecision.DENIED, result.functional)
        assertEquals(ConsentDecision.DENIED, result.analytics)
        assertEquals(AnalyticsConsentMode.OFF, result.analyticsMode)
        assertEquals(ConsentDecision.DENIED, result.marketing)
    }

    @Test
    fun `applyPreset REDUCED_STATS_ONLY grants analytics with REDUCED mode`() {
        val result = consentService.applyPreset(testDeviceId, null, ConsentPreset.REDUCED_STATS_ONLY, null, null)

        assertEquals(ConsentDecision.DENIED, result.functional)
        assertEquals(ConsentDecision.GRANTED, result.analytics)
        assertEquals(AnalyticsConsentMode.REDUCED, result.analyticsMode)
        assertEquals(ConsentDecision.DENIED, result.marketing)
    }

    @Test
    fun `authenticated getPreferences works without device header`() {
        val user = createUser()
        val result = consentService.getPreferences(null, user.id)

        assertEquals(ConsentDecision.UNDECIDED, result.functional)
    }

    @Test
    fun `authenticated updatePreferences creates user consent`() {
        val user = createUser()
        val dto = UpdateConsentDto(functional = ConsentDecision.GRANTED, marketing = ConsentDecision.DENIED)
        val result = consentService.updatePreferences(testDeviceId, user.id, dto, null, null)

        assertEquals(ConsentDecision.GRANTED, result.functional)
        assertEquals(ConsentDecision.DENIED, result.marketing)

        val saved = consentRepo.findCanonicalByUserId(user.id!!)
        assertNotNull(saved)
        assertEquals(user.id, saved!!.userId)
    }

    @Test
    fun `isOutdated true when stored version less than policy version`() {
        val dto = UpdateConsentDto(functional = ConsentDecision.GRANTED)
        consentService.updatePreferences(testDeviceId, null, dto, null, null)

        // Simulate policy version bump by reading the entity and lowering its version
        val entity = consentRepo.findAnonymousByDeviceId(testDeviceId)!!
        entity.consentVersion = 0
        consentRepo.save(entity)

        val result = consentService.getPreferences(testDeviceId, null)
        assertTrue(result.isOutdated)
        assertEquals(ConsentDecision.GRANTED, result.functional) // choices unchanged
    }

    @Test
    fun `mode-only partial update when analytics GRANTED changes mode`() {
        // First set analytics to GRANTED with FULL
        consentService.updatePreferences(
            testDeviceId, null,
            UpdateConsentDto(
                analytics = ConsentDecision.GRANTED,
                analyticsMode = AnalyticsConsentMode.FULL,
            ),
            null, null,
        )

        // Then change mode only
        val result = consentService.updatePreferences(
            testDeviceId, null,
            UpdateConsentDto(analyticsMode = AnalyticsConsentMode.REDUCED),
            null, null,
        )

        assertEquals(AnalyticsConsentMode.REDUCED, result.analyticsMode)
        assertEquals(ConsentDecision.GRANTED, result.analytics) // unchanged
    }

    @Test
    fun `merge on login copies device consent to user when no user consent exists`() {
        // Create anonymous consent
        consentService.applyPreset(testDeviceId, null, ConsentPreset.ACCEPT_ALL, null, null)

        val user = createUser()

        // Merge
        consentService.doMerge(testDeviceId, user.id!!)

        // User consent should exist now
        val userConsent = consentRepo.findCanonicalByUserId(user.id!!)
        assertNotNull(userConsent)
        assertEquals(ConsentDecision.GRANTED, userConsent!!.functional)
        assertEquals(AnalyticsConsentMode.FULL, userConsent.analyticsMode)
    }

    @Test
    fun `merge on login user consent wins when both exist`() {
        val user = createUser()

        // Create user consent (DENIED)
        consentService.applyPreset(testDeviceId, user.id, ConsentPreset.REJECT_NON_ESSENTIAL, null, null)

        // Create device consent (GRANTED) — different device scenario
        val deviceId2 = "other-device"
        consentService.applyPreset(deviceId2, null, ConsentPreset.ACCEPT_ALL, null, null)

        // Merge from device2
        consentService.doMerge(deviceId2, user.id!!)

        // User consent unchanged (user wins)
        val userConsent = consentRepo.findCanonicalByUserId(user.id!!)
        assertEquals(ConsentDecision.DENIED, userConsent!!.functional)
    }

    @Test
    fun `getEffectiveAnalyticsMode returns OFF when no consent`() {
        val mode = consentService.getEffectiveAnalyticsMode(null, "nonexistent-device")
        assertEquals(AnalyticsConsentMode.OFF, mode)
    }

    @Test
    fun `getEffectiveAnalyticsMode returns mode when analytics GRANTED`() {
        consentService.updatePreferences(
            testDeviceId, null,
            UpdateConsentDto(analytics = ConsentDecision.GRANTED, analyticsMode = AnalyticsConsentMode.REDUCED),
            null, null,
        )

        val mode = consentService.getEffectiveAnalyticsMode(null, testDeviceId)
        assertEquals(AnalyticsConsentMode.REDUCED, mode)
    }

    private fun createUser(): User = userRepository.save(User(role = Role.CLIENT))
}
