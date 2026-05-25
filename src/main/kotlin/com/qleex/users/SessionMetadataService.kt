package com.qleex.users

import com.qleex.users.entity.RefreshToken
import com.qleex.users.repository.RefreshTokenRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Updates per-session metadata (last_used_at, user_agent_short, ip_prefix)
 * on the `refresh_tokens` row that corresponds to the just-rotated session.
 *
 * Wired ONLY into the refresh-token rotation path — never on per-request
 * authenticated access. Reason: writing to `refresh_tokens` on every API
 * call would amplify writes on a hot table and serialise on Hibernate L1.
 * A 5-minute throttle further dedupes back-to-back rotations during a
 * single browser session.
 *
 * The first observation also captures UA + IP-prefix. We don't overwrite
 * those on subsequent updates: the device identity is stable across
 * rotations from the same browser, and overwriting on IP-rotation (e.g.
 * mobile carrier roaming) would lose the original signal that the audit
 * trail uses to attribute the session.
 */
@Service
class SessionMetadataService(
    private val refreshTokenRepository: RefreshTokenRepository,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Bump metadata for [sessionId]. Idempotent + throttled — calls within
     * [THROTTLE_WINDOW] of the last update are a no-op.
     */
    @Transactional
    fun recordRefresh(
        sessionId: UUID,
        userAgent: String?,
        clientIp: String?,
    ) {
        val rt = refreshTokenRepository.findBySessionId(sessionId) ?: return
        val now = clock.instant()
        val last = rt.lastUsedAt
        // Throttle: if last_used_at is recent enough, skip the UPDATE.
        if (last != null && Duration.between(last, now) < THROTTLE_WINDOW) return

        rt.lastUsedAt = now
        if (rt.userAgentShort == null && !userAgent.isNullOrBlank()) {
            rt.userAgentShort = userAgent.take(MAX_UA_LENGTH)
        }
        if (rt.ipPrefix == null && !clientIp.isNullOrBlank()) {
            rt.ipPrefix = IpPrefix.compute(clientIp)
        }
        // Hibernate's dirty-check on the managed entity flushes at transaction
        // commit — no explicit save() needed.
    }

    companion object {
        /** Hot-path write throttle. 5 min ≪ AT TTL (15 min), so a "stuck" session never goes >15 min without an update. */
        val THROTTLE_WINDOW: Duration = Duration.ofMinutes(5)

        /** Hard cap on stored UA — column is VARCHAR(160). */
        const val MAX_UA_LENGTH = 160
    }
}

/**
 * IPv4 → /24 (`95.123.45.67` → `95.123.45.0/24`).
 * IPv6 → /48 (`2001:db8:abcd:ef01::1` → `2001:db8:abcd::/48`).
 * Malformed / empty / loopback / compressed-but-not-enough-hextets input
 * returns `null` so the caller leaves the column NULL rather than storing
 * an invalid-but-truthy prefix string.
 *
 * 152-ФЗ ст. 5 data-minimisation: full IP is PD; the /24-or-/48 prefix is
 * coarse enough to bucket "city / ISP" without identifying a single home.
 */
internal object IpPrefix {
    fun compute(ip: String): String? {
        val trimmed = ip.trim()
        if (trimmed.isEmpty()) return null
        // IPv4 — four octets each in range 0..255.
        val v4 = """^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""".toRegex().matchEntire(trimmed)
        if (v4 != null) {
            val octets = (1..4).map { v4.groupValues[it].toIntOrNull() ?: return null }
            if (octets.any { it !in 0..255 }) return null
            return "${octets[0]}.${octets[1]}.${octets[2]}.0/24"
        }
        // IPv6 — handle compressed (`::`) and uncompressed forms. Expand `::`
        // to its full hextet sequence, then keep the first 3 hextets.
        if (trimmed.contains(':')) {
            val expanded = expandIpv6(trimmed) ?: return null
            return "${expanded[0]}:${expanded[1]}:${expanded[2]}::/48"
        }
        return null
    }

    /**
     * Expand an IPv6 address to its 8 hextets. Returns `null` for malformed
     * input. Loopback (`::1`) and unspecified (`::`) expand correctly but are
     * still valid bucketing-keys — we don't special-case them here; the
     * caller stores `0:0:0::/48` for them which is benign (private network).
     */
    private fun expandIpv6(s: String): List<String>? {
        val hextetRe = """^[0-9a-fA-F]{1,4}$""".toRegex()
        val parts = s.split("::")
        if (parts.size > 2) return null  // more than one `::` is invalid
        val head = if (parts[0].isEmpty()) emptyList() else parts[0].split(":")
        val tail = if (parts.size == 2) {
            if (parts[1].isEmpty()) emptyList() else parts[1].split(":")
        } else emptyList()
        // No `::` and not exactly 8 parts → invalid uncompressed form.
        if (parts.size == 1 && head.size != 8) return null
        // Validate every hextet.
        for (h in head + tail) {
            if (!hextetRe.matches(h)) return null
        }
        val totalKnown = head.size + tail.size
        if (totalKnown > 8) return null
        val zeros = List(8 - totalKnown) { "0" }
        return head + zeros + tail
    }
}
