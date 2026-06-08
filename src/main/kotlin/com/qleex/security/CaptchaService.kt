package com.qleex.security

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Service

/**
 * Provider-agnostic captcha gate used by [com.qleex.auth.AuthController].
 *
 * Delegates token verification to the provider selected by
 * `app.security.captcha.provider`:
 *  - [CaptchaProvider.NONE] — short-circuits to `true` (captcha off). Local /
 *    test / e2e, or an emergency prod kill-switch.
 *  - [CaptchaProvider.YANDEX] — [YandexSmartCaptchaService] (prod default).
 *  - [CaptchaProvider.TURNSTILE] — [TurnstileService] (fallback). NB: that
 *    service ALSO self-gates on `app.security.turnstile.enabled`, so selecting
 *    TURNSTILE additionally requires `turnstile.enabled=true` to actually verify.
 *
 * The single delegation point means call sites stay provider-blind and a
 * provider swap is a config change, not a code change. The signature mirrors
 * the per-provider services so AuthController is unchanged across swaps.
 */
@Service
class CaptchaService(
    private val properties: CaptchaProperties,
    private val turnstile: TurnstileService,
    private val yandex: YandexSmartCaptchaService,
    private val meterRegistry: MeterRegistry,
) {
    fun verify(token: String?, clientIp: String?, expectedAction: String): Boolean =
        when (properties.provider) {
            CaptchaProvider.NONE -> {
                meterRegistry.counter("captcha.verify", "provider", "none", "result", "disabled").increment()
                true
            }
            CaptchaProvider.YANDEX -> yandex.verify(token, clientIp, expectedAction)
            CaptchaProvider.TURNSTILE -> turnstile.verify(token, clientIp, expectedAction)
        }
}
