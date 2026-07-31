package com.qleex.config

import com.qleex.auth.PhoneAuthFeatureFlag
import com.qleex.auth.TelegramMiniAppProperties
import com.qleex.auth.identity.IdentityManagementProperties
import com.qleex.auth.sender.PhoneManagementProperties
import com.qleex.common.response.ApiResponse
import com.qleex.featureflags.FeatureFlagService
import com.qleex.notifications.email.EmailManagementProperties
import com.qleex.payments.PaymentsFeatureFlag
import com.qleex.security.TurnstileProperties
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.util.concurrent.TimeUnit

/**
 * `GET /api/v1/public/config` — unauthenticated client bootstrap.
 *
 * Returns feature flags (which UI surfaces to render), per-feature kill-switches
 * (fast incident lever), and the minimum-supported-app-version floors. Public by
 * `SecurityConfig` (the public API namespace is permitAll).
 *
 * Cached `max-age=60` to absorb launch/deploy thundering-herd; combined with the
 * Unleash provider's ~10s poll this bounds kill-switch propagation to roughly a
 * minute. The client re-fetches on app-foreground (not only first launch) and must
 * **fail open to last-known-good / the same safe defaults** if a fetch fails, so
 * this endpoint is never a hard launch SPOF.
 *
 * All flag values come from the live beans/properties — no second source of truth.
 */
@RestController
class PublicConfigController(
    private val paymentsFeatureFlag: PaymentsFeatureFlag,
    private val phoneAuthFeatureFlag: PhoneAuthFeatureFlag,
    private val telegramMiniAppProperties: TelegramMiniAppProperties,
    private val turnstileProperties: TurnstileProperties,
    private val phoneManagementProperties: PhoneManagementProperties,
    private val identityManagementProperties: IdentityManagementProperties,
    private val emailManagementProperties: EmailManagementProperties,
    private val featureFlags: FeatureFlagService,
    private val clientConfig: ClientConfigProperties,
    private val magicLinkProperties: com.qleex.auth.magiclink.MagicLinkProperties,
    private val referralProperties: com.qleex.referral.ReferralProperties,
    private val legalProperties: com.qleex.notifications.content.LegalProperties,
) {

    @GetMapping("/api/v1/public/config")
    fun config(): ResponseEntity<ApiResponse<PublicConfigDto>> {
        val dto = PublicConfigDto(
            featureFlags = FeatureFlagsDto(
                paymentsEnabled = paymentsFeatureFlag.isEnabled,
                phoneAuthEnabled = phoneAuthFeatureFlag.isEnabled,
                telegramMiniAppEnabled = telegramMiniAppProperties.enabled,
                turnstileEnabled = turnstileProperties.enabled,
                phoneManagementEnabled = phoneManagementProperties.enabled,
                identityManagementEnabled = identityManagementProperties.enabled,
                emailManagementEnabled = emailManagementProperties.enabled,
                magicLinkEnabled = magicLinkProperties.enabled,
                referralEnabled = referralProperties.enabled,
            ),
            killSwitches = KillSwitchesDto(
                // money/auth → fail-closed (default=false); reversible UI → fail-open (default=true)
                booking = featureFlags.isEnabled("mobile.booking.enabled", default = true),
                chat = featureFlags.isEnabled("mobile.chat.enabled", default = true),
                giftCards = featureFlags.isEnabled("mobile.gift-cards.enabled", default = true),
                payments = featureFlags.isEnabled("mobile.payments.enabled", default = false),
            ),
            // Один источник правды с подвалом писем: те же app.legal.* свойства.
            // Разъезд «на сайте одни реквизиты, в письме другие» исключён по построению.
            legal = LegalIdentityDto(
                entityName = legalProperties.entityName,
                entityInn = legalProperties.entityInn,
                entityOgrn = legalProperties.entityOgrn,
                entityAddress = legalProperties.entityAddress,
                entityRegistrar = legalProperties.entityRegistrar,
                supportEmail = legalProperties.supportEmail,
            ),
            minSupportedAppVersion = MinAppVersionDto(
                soft = clientConfig.minAppVersion.soft.let { PlatformVersionsDto(it.ios, it.android) },
                hard = clientConfig.minAppVersion.hard.let { PlatformVersionsDto(it.ios, it.android) },
            ),
        )
        return ResponseEntity.ok()
            .cacheControl(CacheControl.maxAge(60, TimeUnit.SECONDS).cachePublic())
            .body(ApiResponse.success(dto))
    }
}
