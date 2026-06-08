package com.qleex.security

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Yandex SmartCaptcha configuration.
 *
 * Bot-challenge gate on auth endpoints, verified server-side by
 * [YandexSmartCaptchaService] against the SmartCaptcha `/validate` API.
 *
 * The CLIENT key (public) is bundled into the frontend at build time via
 * `NEXT_PUBLIC_YANDEX_CAPTCHA_CLIENT_KEY` in `qleex-web` — it is NOT configured
 * here. Only the SERVER key (secret) lives in this config + Lockbox
 * (`YANDEX_CAPTCHA_SERVER_KEY`).
 *
 * Unlike Turnstile this provider has no per-action token binding; the
 * `expectedAction` argument is kept for interface symmetry and metric
 * labelling only.
 */
@ConfigurationProperties(prefix = "app.security.captcha.yandex")
data class YandexSmartCaptchaProperties(
    val serverKey: String = "",
    val validateUrl: String = "https://smartcaptcha.yandexcloud.net/validate",
)
