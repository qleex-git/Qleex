package com.qleex.notifications.transport

import com.qleex.consent.ConsentService
import com.qleex.consent.enums.AnalyticsConsentMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.UUID

/**
 * Pins invariant 1 of `~/.claude/plans/wobbly-popping-parasol.md`:
 *
 * > Open / Click tracking is gated on explicit ANALYTICS consent.
 *
 * The Postbox `TRANSACTIONAL_TRACKED` configuration set publishes Open / Click events.
 * Selecting it at send time without `analytics == FULL` would leak a per-user sign-in
 * trail to the Postbox dashboard — and worse, route open beacons through every email
 * regardless of consent. The gate is **infrastructure-level**, not header-level, because
 * a future refactor that drops a per-message TrackOpens flag would silently break the
 * invariant; selecting the wrong configuration set would not (Postbox treats
 * `TRANSACTIONAL_UNTRACKED` as the source of truth for what events to emit).
 *
 * Two failure modes this guards against:
 *  - Future code adds a new consent mode (e.g. `LIMITED`) and the picker silently routes
 *    it as TRACKED → caught here (every non-FULL mode falls through to UNTRACKED).
 *  - Refactor accidentally swaps the branches → caught.
 *
 * Defense-in-depth at webhook time lives in `EmailEngagementService.recordIfConsented`
 * (re-checks consent before persisting an engagement row); this test pins the primary
 * send-time gate only.
 */
@ExtendWith(MockitoExtension::class)
class ConsentGateAtSendTimeTest {

    private val consentService: ConsentService = mock()
    private val picker = ConfigurationSetPicker(consentService)
    private val userId: UUID = UUID.fromString("00000000-0000-0000-0000-0000000000aa")

    @Test
    fun `FULL consent picks TRANSACTIONAL_TRACKED`() {
        whenever(consentService.getEffectiveAnalyticsMode(eq(userId), isNull())).thenReturn(AnalyticsConsentMode.FULL)

        assertEquals(ConfigurationSet.TRANSACTIONAL_TRACKED, picker.forSend(userId))
    }

    @TestFactory
    fun `every non-FULL consent mode picks TRANSACTIONAL_UNTRACKED`(): List<DynamicTest> {
        // Asserting the WHOLE enum minus FULL forces a test failure when a new mode is
        // added — the engineer adding it must decide explicitly whether it grants tracking
        // (and update both this test and the picker if so). Fail-closed by default.
        return AnalyticsConsentMode.values()
            .filter { it != AnalyticsConsentMode.FULL }
            .map { mode ->
                DynamicTest.dynamicTest("$mode → TRANSACTIONAL_UNTRACKED") {
                    whenever(consentService.getEffectiveAnalyticsMode(eq(userId), isNull())).thenReturn(mode)
                    assertEquals(ConfigurationSet.TRANSACTIONAL_UNTRACKED, picker.forSend(userId))
                }
            }
    }

    @Test
    fun `picker uses user-level lookup (deviceId is null)`() {
        // The send-time gate is necessarily user-level: Postbox sends are not device-bound.
        // ConsentService must be called with deviceId=null so the resolver applies the
        // user-level sentinel (`user:<id>`) rather than searching a per-device opt-out row
        // that doesn't exist in the send path.
        whenever(consentService.getEffectiveAnalyticsMode(eq(userId), isNull())).thenReturn(AnalyticsConsentMode.FULL)

        picker.forSend(userId)

        org.mockito.kotlin.verify(consentService).getEffectiveAnalyticsMode(eq(userId), isNull())
    }
}
