package com.qleex.security

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.context.annotation.Profile
import org.springframework.stereotype.Component

/**
 * Fail-fast guard for captcha misconfiguration on prod / staging.
 *
 * Catches the partial-config mistake that would otherwise reject every auth
 * request silently (operator selected a provider but forgot its key in
 * Lockbox): the captcha gate fails closed, so a blank key bricks login. Better
 * to refuse to boot with a clear message.
 *
 * Active only on `prod` / `staging`; local / test / e2e legitimately run with
 * `provider=NONE`. Mirrors [TurnstileStartupValidator] (which still validates
 * the Turnstile-specific config when that provider is active).
 */
@Component
@Profile("prod", "staging")
class CaptchaStartupValidator(
    private val captcha: CaptchaProperties,
    private val yandex: YandexSmartCaptchaProperties,
    private val turnstile: TurnstileProperties,
) {
    private val log = LoggerFactory.getLogger(CaptchaStartupValidator::class.java)

    @PostConstruct
    fun validate() {
        when (captcha.provider) {
            // This validator only runs on prod/staging (@Profile). NONE there is never
            // legitimate — auth endpoints would be bot-protected by rate-limiting alone — so
            // fail the boot rather than silently warn. (local/test/e2e run NONE legitimately,
            // and this bean isn't active in those profiles.)
            CaptchaProvider.NONE ->
                error(
                    "Captcha DISABLED (app.security.captcha.provider=NONE) on a prod/staging boot — " +
                        "auth endpoints would rely on rate-limiting ALONE. Set CAPTCHA_PROVIDER=YANDEX.",
                )

            CaptchaProvider.YANDEX -> {
                check(yandex.serverKey.isNotBlank()) {
                    "app.security.captcha.provider=YANDEX but app.security.captcha.yandex.server-key is blank — " +
                        "set YANDEX_CAPTCHA_SERVER_KEY in Lockbox (qleex-prod-app-env)."
                }
                log.info("Captcha provider=YANDEX validated (SmartCaptcha server key present).")
            }

            CaptchaProvider.TURNSTILE -> {
                check(turnstile.enabled) {
                    "app.security.captcha.provider=TURNSTILE but app.security.turnstile.enabled=false — " +
                        "Turnstile would never actually verify. Set TURNSTILE_ENABLED=true."
                }
                check(turnstile.secretKey.isNotBlank()) {
                    "app.security.captcha.provider=TURNSTILE but app.security.turnstile.secret-key is blank — " +
                        "set TURNSTILE_SECRET_KEY in Lockbox."
                }
                log.info("Captcha provider=TURNSTILE validated.")
            }
        }
    }
}
