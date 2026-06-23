package com.qleex.calendarsync.caldav

import com.qleex.common.exception.BusinessRuleException
import java.net.InetAddress
import java.net.URI

/**
 * T2.2 — SSRF guard for the master-supplied CalDAV collection URL. The server fetches this URL, so an
 * unvalidated value lets a master point Qleex at internal services / cloud metadata (169.254.169.254) /
 * loopback. This enforces: absolute https, no credentials in the URL, and — crucially — the host must
 * NOT resolve to a private / loopback / link-local / reserved address.
 *
 * Defence-in-depth: validated at connect-time (reject a bad URL before storing) AND the client disables
 * redirect-following (a trusted host can't 302 to an internal target). A residual DNS-rebinding window
 * remains (host resolves public at connect, private at fetch) — fully closing it needs IP pinning in the
 * HTTP layer; documented as a known limitation.
 */
object CalDavUrlGuard {

    /** Throws [BusinessRuleException] if the URL is unsafe to fetch. */
    fun validate(rawUrl: String?) {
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

        val addresses = try {
            InetAddress.getAllByName(host)
        } catch (_: Exception) {
            throw BusinessRuleException("Не удалось разрешить адрес CalDAV-сервера")
        }
        if (addresses.isEmpty() || addresses.any { isReserved(it) }) {
            throw BusinessRuleException("Адрес CalDAV указывает на внутренний или закрытый хост")
        }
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
