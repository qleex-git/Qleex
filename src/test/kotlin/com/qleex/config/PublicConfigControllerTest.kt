package com.qleex.config

import com.qleex.auth.PhoneAuthFeatureFlag
import com.qleex.auth.PhoneAuthProperties
import com.qleex.auth.TelegramMiniAppProperties
import com.qleex.auth.identity.IdentityManagementProperties
import com.qleex.auth.sender.PhoneManagementProperties
import com.qleex.featureflags.FeatureFlagService
import com.qleex.notifications.email.EmailManagementProperties
import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.PaymentsFeatureFlag
import com.qleex.security.TurnstileProperties
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders

/**
 * Controller-shape test for `GET /api/v1/public/config` via standaloneSetup —
 * verifies payload, Cache-Control, and kill-switch fail-open. The unauthenticated
 * reachability through the real SecurityConfig is asserted separately in
 * `SecurityConfigNonE2ETest`.
 */
class PublicConfigControllerTest {

    // FeatureFlagService that always returns the caller's `default` — simulates the
    // provider being absent/unreachable, exercising the fail-open kill-switch path.
    private val failOpenFlags = object : FeatureFlagService {
        override fun isEnabled(flag: String, default: Boolean): Boolean = default
    }

    private val controller = PublicConfigController(
        paymentsFeatureFlag = PaymentsFeatureFlag(PaymentFlowProperties(enabled = false)),
        phoneAuthFeatureFlag = PhoneAuthFeatureFlag(PhoneAuthProperties(enabled = true)),
        telegramMiniAppProperties = TelegramMiniAppProperties(enabled = true),
        turnstileProperties = TurnstileProperties(enabled = false),
        phoneManagementProperties = PhoneManagementProperties(enabled = false),
        identityManagementProperties = IdentityManagementProperties(enabled = false),
        emailManagementProperties = EmailManagementProperties(enabled = false),
        magicLinkProperties = com.qleex.auth.magiclink.MagicLinkProperties(enabled = true),
        referralProperties = com.qleex.referral.ReferralProperties(enabled = false),
        featureFlags = failOpenFlags,
        clientConfig = ClientConfigProperties(
            minAppVersion = ClientConfigProperties.MinAppVersion(
                soft = ClientConfigProperties.PlatformVersions(ios = "1.2.0", android = "1.3.0"),
                hard = ClientConfigProperties.PlatformVersions(ios = "1.0.0", android = "1.0.0"),
            ),
        ),
    )

    private val mockMvc = MockMvcBuilders.standaloneSetup(controller).build()

    @Test
    fun `returns whitelisted flags, version floors and Cache-Control`() {
        mockMvc.perform(get("/api/v1/public/config"))
            .andExpect(status().isOk)
            .andExpect(header().string("Cache-Control", containsString("max-age=60")))
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.featureFlags.paymentsEnabled").value(false))
            .andExpect(jsonPath("$.data.featureFlags.phoneAuthEnabled").value(true))
            .andExpect(jsonPath("$.data.featureFlags.telegramMiniAppEnabled").value(true))
            .andExpect(jsonPath("$.data.featureFlags.turnstileEnabled").value(false))
            .andExpect(jsonPath("$.data.featureFlags.magicLinkEnabled").value(true))
            .andExpect(jsonPath("$.data.minSupportedAppVersion.soft.ios").value("1.2.0"))
            .andExpect(jsonPath("$.data.minSupportedAppVersion.soft.android").value("1.3.0"))
            .andExpect(jsonPath("$.data.minSupportedAppVersion.hard.ios").value("1.0.0"))
    }

    @Test
    fun `kill-switches fail open or closed by default when flag provider is unavailable`() {
        mockMvc.perform(get("/api/v1/public/config"))
            .andExpect(status().isOk)
            // reversible UI features fail OPEN (default=true)
            .andExpect(jsonPath("$.data.killSwitches.booking").value(true))
            .andExpect(jsonPath("$.data.killSwitches.chat").value(true))
            .andExpect(jsonPath("$.data.killSwitches.giftCards").value(true))
            // money/auth features fail CLOSED (default=false)
            .andExpect(jsonPath("$.data.killSwitches.payments").value(false))
    }
}
