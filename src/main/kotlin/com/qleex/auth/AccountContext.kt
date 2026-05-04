package com.qleex.auth

import com.qleex.users.enums.Role
import java.net.URI

enum class AccountContext {
    CLIENT, MASTER;

    fun toRole(): Role = when (this) {
        CLIENT -> Role.CLIENT
        MASTER -> Role.MASTER
    }

    companion object {
        /** Parse header value. Returns null if blank/invalid (NOT throws). */
        fun fromHeader(value: String?): AccountContext? {
            if (value.isNullOrBlank()) return null
            return entries.find { it.name.equals(value.trim(), ignoreCase = true) }
        }

        /**
         * Derive from hostname. Returns MASTER only for master.* hosts.
         * Returns null for everything else (qleex.com, admin.*, localhost, unknown)
         * — caller must apply fallback.
         */
        fun fromHost(host: String?): AccountContext? {
            val h = host?.lowercase()?.trim()?.split(":")?.first() ?: return null
            return if (h.startsWith("master.")) MASTER else null
        }

        /**
         * Resolution chain: Host > Origin host > CLIENT.
         *
         * X-Registration-Context header is intentionally NOT used — it was
         * client-controllable and allowed privilege escalation to MASTER role.
         * Context is derived exclusively from the trusted Host/Origin headers
         * (set by the reverse proxy / browser, not user-controlled).
         */
        fun resolve(
            @Suppress("UNUSED_PARAMETER") header: String?,
            host: String?,
            origin: String?,
        ): AccountContext {
            // `header` parameter is intentionally ignored — kept in signature only for
            // call-site stability. Wiring it back in would re-introduce the
            // privilege-escalation vector that was patched here. Do NOT remove the
            // suppression without first removing the parameter and updating callers.
            fromHost(host)?.let { return it }
            val originHost = origin?.let { runCatching { URI(it).host }.getOrNull() }
            fromHost(originHost)?.let { return it }
            return CLIENT
        }
    }
}
