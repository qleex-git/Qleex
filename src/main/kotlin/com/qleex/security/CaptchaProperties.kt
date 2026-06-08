package com.qleex.security

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Top-level captcha selector. Picks WHICH provider verifies the bot-challenge
 * token on auth endpoints (see [com.qleex.auth.AuthController]); the chosen
 * provider's own config ([TurnstileProperties] / [YandexSmartCaptchaProperties])
 * carries its keys.
 *
 * Default [CaptchaProvider.NONE] is intentional and fail-safe: a deploy that
 * boots without `CAPTCHA_PROVIDER` set must NOT reject every OTP request (which
 * would lock everyone out of login). The operator opts in explicitly via
 * `CAPTCHA_PROVIDER=YANDEX` + the provider's server key in Lockbox.
 * [CaptchaStartupValidator] catches the partial-config case (provider set but
 * its key blank) at boot on prod/staging.
 */
@ConfigurationProperties(prefix = "app.security.captcha")
data class CaptchaProperties(
    val provider: CaptchaProvider = CaptchaProvider.NONE,
)
