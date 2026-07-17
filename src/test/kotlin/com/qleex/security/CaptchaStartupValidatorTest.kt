package com.qleex.security

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow

/**
 * The validator is @Profile("prod","staging"), so it only ever runs where captcha MUST be
 * active. These tests lock in that prod/staging boot FAILS (not just warns) on a disabled or
 * partially-configured captcha, closing the fail-open the security audit flagged.
 */
class CaptchaStartupValidatorTest {

    private fun validator(
        captcha: CaptchaProperties,
        yandex: YandexSmartCaptchaProperties = YandexSmartCaptchaProperties(),
        turnstile: TurnstileProperties = TurnstileProperties(),
    ) = CaptchaStartupValidator(captcha, yandex, turnstile)

    @Test
    fun `provider NONE fails the boot on prod or staging`() {
        assertThrows(IllegalStateException::class.java) {
            validator(CaptchaProperties(provider = CaptchaProvider.NONE)).validate()
        }
    }

    @Test
    fun `provider YANDEX with a blank server key fails the boot`() {
        assertThrows(IllegalStateException::class.java) {
            validator(
                CaptchaProperties(provider = CaptchaProvider.YANDEX),
                yandex = YandexSmartCaptchaProperties(serverKey = ""),
            ).validate()
        }
    }

    @Test
    fun `provider YANDEX with a server key passes`() {
        assertDoesNotThrow {
            validator(
                CaptchaProperties(provider = CaptchaProvider.YANDEX),
                yandex = YandexSmartCaptchaProperties(serverKey = "present"),
            ).validate()
        }
    }

    @Test
    fun `provider TURNSTILE with enabled=false fails the boot`() {
        assertThrows(IllegalStateException::class.java) {
            validator(
                CaptchaProperties(provider = CaptchaProvider.TURNSTILE),
                turnstile = TurnstileProperties(enabled = false, secretKey = "present"),
            ).validate()
        }
    }

    @Test
    fun `provider TURNSTILE with a blank secret key fails the boot`() {
        assertThrows(IllegalStateException::class.java) {
            validator(
                CaptchaProperties(provider = CaptchaProvider.TURNSTILE),
                turnstile = TurnstileProperties(enabled = true, secretKey = ""),
            ).validate()
        }
    }

    @Test
    fun `provider TURNSTILE enabled with a secret key passes`() {
        assertDoesNotThrow {
            validator(
                CaptchaProperties(provider = CaptchaProvider.TURNSTILE),
                turnstile = TurnstileProperties(enabled = true, secretKey = "present"),
            ).validate()
        }
    }
}
