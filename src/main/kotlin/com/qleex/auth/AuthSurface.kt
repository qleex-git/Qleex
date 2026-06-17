package com.qleex.auth

import java.net.URI

/**
 * The product surface a session belongs to, derived from the request host/origin.
 *
 * Access + refresh tokens are bound to the surface they were minted for so a
 * session created on one subdomain (e.g. `master.qleex.com`) can't be replayed
 * on another (`admin.qleex.com` / `support.qleex.com`). This is the backend half
 * of the cross-surface session-isolation fix — defence-in-depth on top of the
 * host-only session cookies on the web client.
 *
 * Unlike [AccountContext] (CLIENT|MASTER only, persisted on the User) and
 * [StaffAudience] (ADMIN|SUPPORT, email-template only), this covers ALL four
 * surfaces and is purely request-derived — it is never stored on the User.
 */
enum class AuthSurface {
    CLIENT, MASTER, ADMIN, SUPPORT;

    companion object {
        /** Map a hostname to its surface, or null if it isn't a recognised surface host. */
        fun fromHost(host: String?): AuthSurface? {
            val h = host?.lowercase()?.trim()?.substringBefore(":") ?: return null
            return when {
                h.startsWith("master.") -> MASTER
                h.startsWith("admin.") -> ADMIN
                h.startsWith("support.") -> SUPPORT
                h == "qleex.com" || h == "www.qleex.com" -> CLIENT
                else -> null // api.* / localhost / unknown → caller decides
            }
        }

        /**
         * Resolve the surface for ISSUE time. Resolution chain:
         *   X-Qleex-Surface header (BFF-forwarded surface host) > Host > Origin host.
         * Defaults to [CLIENT] when nothing matches (e.g. a native mobile client
         * hitting `api.qleex.com` with no surface signal — the original single
         * consumer surface).
         */
        fun resolve(surfaceHeader: String?, host: String?, origin: String?): AuthSurface =
            resolveOrNull(surfaceHeader, host, origin) ?: CLIENT

        /**
         * Resolve the surface only when it can be determined unambiguously; returns
         * null otherwise (api host with no Origin, non-browser client, …). Callers
         * enforcing surface-binding MUST treat null as "can't tell → don't enforce"
         * so non-browser / legacy traffic is never rejected.
         */
        fun resolveOrNull(surfaceHeader: String?, host: String?, origin: String?): AuthSurface? {
            fromHost(surfaceHeader)?.let { return it }
            fromHost(host)?.let { return it }
            val originHost = origin?.let { runCatching { URI(it).host }.getOrNull() }
            return fromHost(originHost)
        }

        /** Parse a stored/claim value back to the enum, null if blank/unknown. */
        fun fromName(value: String?): AuthSurface? {
            if (value.isNullOrBlank()) return null
            return entries.find { it.name.equals(value.trim(), ignoreCase = true) }
        }
    }
}
