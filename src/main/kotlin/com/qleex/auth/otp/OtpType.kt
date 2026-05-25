package com.qleex.auth.otp

/**
 * Namespace for OTP requests, mirrored 1-1 by the `otp_codes.type` CHECK constraint
 * (V1 + V4 + V50 + V70). Each value gets its own (identifier × type) rate-limit bucket
 * so one flow's budget cannot exhaust another's.
 *
 *  - PHONE          — phone-OTP login.
 *  - EMAIL          — email-OTP login.
 *  - TELEGRAM_LOGIN — Telegram deep-link sign-in.
 *  - EMAIL_STAFF    — staff-only email login channel (V4).
 *  - EMAIL_ADD      — phone-OTP user attaching a first verified email (V50).
 *  - EMAIL_CHANGE   — already-linked email is being swapped for a new one (V50).
 *  - PHONE_ADD      — email-OTP user attaching a first verified phone (V70 / Stage 3).
 *  - PHONE_CHANGE   — already-linked phone is being swapped for a new one (V70 / Stage 3).
 */
enum class OtpType {
    PHONE, EMAIL, TELEGRAM_LOGIN, EMAIL_STAFF, EMAIL_ADD, EMAIL_CHANGE, PHONE_ADD, PHONE_CHANGE
}
