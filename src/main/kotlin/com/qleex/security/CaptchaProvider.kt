package com.qleex.security

/**
 * The bot-challenge provider that gates auth endpoints.
 *
 * - [NONE] — captcha disabled (CaptchaService short-circuits to `true`). Used
 *   in local / test / e2e, or as an emergency kill-switch in prod.
 * - [YANDEX] — Yandex SmartCaptcha (RU-hosted, reliable in RU, adaptive). The
 *   prod default since 2026-06-08.
 * - [TURNSTILE] — Cloudflare Turnstile. Retained as a fallback provider; its
 *   widget is hosted on Cloudflare's edge, which is unreliable in RU, so it is
 *   not the prod default.
 *
 * Selected by `app.security.captcha.provider` (env `CAPTCHA_PROVIDER`).
 */
enum class CaptchaProvider { NONE, YANDEX, TURNSTILE }
