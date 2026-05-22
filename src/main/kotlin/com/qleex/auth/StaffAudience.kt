package com.qleex.auth

/**
 * Sub-site context for staff OTP emails.
 *
 * The `/api/v1/auth/staff/email/request` endpoint is shared between
 * admin.qleex.com, support.qleex.com, and other staff sub-sites. At send
 * time we can't lookup the user's Role without leaking email existence,
 * but the browser's Origin header tells us WHICH staff sub-site the
 * request came from — that's enough to pick the matching email template.
 *
 * - `ADMIN`   → otp-login-admin    (admin.qleex.com auth-page theme)
 * - `SUPPORT` → otp-login-support  (support.qleex.com auth-page theme)
 *
 * Default fallback when Origin doesn't match either subdomain: `ADMIN`.
 * Admin treatment is utility-first and works visually for finance /
 * super_admin / unknown contexts too.
 */
enum class StaffAudience {
    ADMIN,
    SUPPORT,
    ;

    companion object {
        fun fromHost(host: String?): StaffAudience? {
            val h = host?.lowercase()?.trim()?.split(":")?.first() ?: return null
            return when {
                h.startsWith("support.") -> SUPPORT
                h.startsWith("admin.") -> ADMIN
                else -> null
            }
        }

        /**
         * Resolution chain: Host > Origin host > ADMIN (default).
         * Mirrors [AccountContext.resolve] pattern — trust the proxy-set
         * Host header first, fall back to browser Origin, default to ADMIN.
         */
        fun resolve(host: String?, origin: String?): StaffAudience {
            fromHost(host)?.let { return it }
            val originHost = origin?.let {
                runCatching { java.net.URI(it).host }.getOrNull()
            }
            fromHost(originHost)?.let { return it }
            return ADMIN
        }
    }
}
