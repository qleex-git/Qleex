package com.qleex.calendarsync.caldav

import com.qleex.common.exception.BusinessRuleException
import java.net.IDN
import java.net.InetAddress
import java.net.URI

/**
 * T2.2 — SSRF guard for the master-supplied CalDAV collection URL. The server fetches this URL, so an
 * unvalidated value lets a master point Qleex at internal services / cloud metadata (169.254.169.254) /
 * loopback. This enforces: absolute https, no credentials in the URL, and — crucially — the host must
 * NOT resolve to a private / loopback / link-local / reserved address.
 *
 * Defence-in-depth: validated at connect-time AND re-validated immediately before every fetch (see
 * [com.qleex.calendarsync.caldav.CalDavCalendarSyncPort]) so a host can't resolve public at connect then
 * be repointed to a private/metadata IP before a later scheduled sync; the client also disables
 * redirect-following (a trusted host can't 302 to an internal target). A sub-request TOCTOU remains (the
 * HTTP client re-resolves between this check and the socket connect) — fully closing that needs IP
 * pinning in the HTTP layer.
 */
object CalDavUrlGuard {

    /**
     * Validates the URL is safe to fetch and returns its IDN-normalised, lower-cased host. Throws
     * [BusinessRuleException] if the URL is unsafe. The returned host lets the caller pin a provider's
     * PII-locality decision to the actual host (see [com.qleex.calendarsync.CalendarPiiPolicy]).
     */
    fun validate(rawUrl: String?): String {
        val url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) throw BusinessRuleException("Адрес CalDAV не указан")

        val uri = try {
            URI(url)
        } catch (_: Exception) {
            throw BusinessRuleException("Некорректный адрес CalDAV")
        }
        if (!uri.isAbsolute || uri.isOpaque) throw BusinessRuleException("Адрес CalDAV должен быть абсолютным URL")
        if (!uri.scheme.equals("https", ignoreCase = true)) throw BusinessRuleException("Адрес CalDAV должен использовать https")
        if (uri.rawUserInfo != null) throw BusinessRuleException("Адрес CalDAV не должен содержать логин:пароль")
        val host = uri.host?.lowercase()?.trimEnd('.')
            ?: throw BusinessRuleException("Некорректный хост в адресе CalDAV")

        // IDN/punycode-normalise a Unicode host to its ASCII form BEFORE resolving, so a Unicode-lookalike
        // host can't read as one string while resolving to a private IP. Pure-ASCII hosts (normal domains,
        // IPv4/IPv6 literals) are left untouched — IDN.toASCII would choke on IPv6 brackets.
        val normalizedHost = if (host.any { it.code > 0x7f }) {
            try {
                IDN.toASCII(host)
            } catch (_: IllegalArgumentException) {
                throw BusinessRuleException("Некорректный хост в адресе CalDAV")
            }
        } else {
            host
        }

        val addresses = try {
            InetAddress.getAllByName(normalizedHost)
        } catch (_: Exception) {
            throw BusinessRuleException("Не удалось разрешить адрес CalDAV-сервера")
        }
        if (addresses.isEmpty() || addresses.any { isReserved(it) }) {
            throw BusinessRuleException("Адрес CalDAV указывает на внутренний или закрытый хост")
        }
        return normalizedHost
    }

    /** True if the address is in a range that must never be fetched from a user-supplied URL. */
    private fun isReserved(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) {
            return true
        }
        val b = addr.address
        return when (b.size) {
            // IPv4: 169.254/16 (metadata/link-local — also covered above), 100.64/10 (CGNAT).
            4 -> {
                val o0 = b[0].toInt() and 0xff
                val o1 = b[1].toInt() and 0xff
                (o0 == 169 && o1 == 254) || (o0 == 100 && o1 in 64..127)
            }
            // IPv6 ULA fc00::/7 (Java's isSiteLocalAddress misses it — it checks the deprecated fec0::/10).
            16 -> (b[0].toInt() and 0xfe) == 0xfc
            else -> false
        }
    }
}
