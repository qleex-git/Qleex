package com.qleex.security

import jakarta.servlet.http.HttpServletRequest
import org.springframework.stereotype.Component
import java.net.InetAddress

/**
 * Resolves the real client IP from an incoming HTTP request.
 *
 * XFF / Forwarded headers are trusted **only** when remoteAddr belongs to a configured
 * trusted proxy CIDR (e.g. nginx running on 127.0.0.1). This prevents spoofing:
 * a direct connection with a public remoteAddr cannot forge X-Forwarded-For.
 *
 * Header priority (highest first):
 *   1. Forwarded (RFC 7239) — `for=<ip>` entries, scanned right-to-left
 *   2. X-Forwarded-For — scanned right-to-left, first non-trusted entry wins
 *   3. X-Real-IP
 *   4. remoteAddr (fallback)
 *
 * **Why right-to-left:** nginx (and most reverse proxies) append the connecting
 * client IP to any incoming XFF. An attacker submitting `X-Forwarded-For: <spoof>`
 * to the proxy results in the server seeing `<spoof>, <real_client>`. The
 * rightmost non-trusted entry is the only IP guaranteed to have been written by
 * a trusted hop (the proxy, observing the client's actual remoteAddr). Walking
 * from the left would return the spoofed value. See the F1 audit finding.
 */
@Component
class ClientIpResolver(private val props: IpSecurityProperties) {

    fun resolve(request: HttpServletRequest): String {
        val remoteAddr = request.remoteAddr ?: "unknown"
        if (!isTrustedProxy(remoteAddr)) return remoteAddr

        request.getHeader("Forwarded")?.let { hdr ->
            rightmostNonTrustedFromForwarded(hdr)?.let { return it }
        }
        request.getHeader("X-Forwarded-For")?.let { hdr ->
            hdr.split(",").asReversed()
                .map { stripPort(it.trim()) }
                .firstOrNull { it.isNotBlank() && !isTrustedProxy(it) }
                ?.let { return it }
        }
        request.getHeader("X-Real-IP")?.let { hdr ->
            stripPort(hdr.trim()).takeIf { !isTrustedProxy(it) }?.let { return it }
        }
        return remoteAddr
    }

    /**
     * Like [resolve], but additionally honors a custom internal header (e.g.
     * `X-Qleex-Geo-IP`) when [HttpServletRequest.getRemoteAddr] is in the
     * trusted-proxy CIDR. Used by endpoints that are normally relayed by
     * Next.js middleware on loopback — without this, every middleware-relayed
     * request collapses to a single rate-limit / cache bucket keyed on
     * `127.0.0.1`. Nginx is configured to strip `X-Qleex-*` from public
     * traffic (see deploy/nginx/qleex.conf), so the only path for this header
     * to reach the backend is via internal-proxy connections.
     */
    fun resolveAllowingHeader(request: HttpServletRequest, customHeader: String): String {
        val remoteAddr = request.remoteAddr ?: "unknown"
        if (isTrustedProxy(remoteAddr)) {
            request.getHeader(customHeader)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.let { return it }
        }
        return resolve(request)
    }

    fun isTrustedProxy(ip: String): Boolean {
        if (ip == "unknown") return false
        val cleanIp = stripPort(ip)
        val addr = runCatching { InetAddress.getByName(cleanIp) }.getOrNull() ?: return false
        return props.trustedProxies.any { cidr -> isInCidr(addr, cidr) }
    }

    /**
     * Checks whether [ip] is contained in any of [cidrs].
     * Used externally (e.g. webhook allowlist checks).
     */
    fun isInAnyCidr(ip: String, cidrs: List<String>): Boolean {
        val addr = runCatching { InetAddress.getByName(stripPort(ip)) }.getOrNull() ?: return false
        return cidrs.any { cidr -> isInCidr(addr, cidr) }
    }

    /**
     * Walks RFC 7239 `Forwarded: for=<ip>; ..., for=<ip>; ...` entries right-to-left
     * and returns the first non-trusted IP. Same anti-spoofing rationale as XFF.
     */
    private fun rightmostNonTrustedFromForwarded(hdr: String): String? {
        for (entry in hdr.split(",").asReversed()) {
            val ip = parseForwardedEntry(entry.trim()) ?: continue
            if (!isTrustedProxy(ip)) return ip
        }
        return null
    }

    /** Parses a single RFC 7239 entry like "for=203.0.113.1;proto=https" or "for=\"[2001:db8::1]\"". */
    private fun parseForwardedEntry(entry: String): String? {
        val forToken = entry.split(";")
            .firstOrNull { it.trim().startsWith("for=", ignoreCase = true) } ?: return null
        val value = forToken.substringAfter("=", "").trim().trim('"')
        if (value.startsWith("[")) {
            return value.substringAfter("[").substringBefore("]").takeIf { it.isNotBlank() }
        }
        return stripPort(value).takeIf { it.isNotBlank() }
    }

    /** Strips the port suffix from "203.0.113.1:1234" → "203.0.113.1" or "[::1]:8080" → "::1". */
    internal fun stripPort(raw: String): String {
        if (raw.startsWith("[")) {
            return raw.substringAfter("[").substringBefore("]")
        }
        // Bare IPv6 addresses contain multiple colons — no port suffix possible, return as-is.
        if (raw.count { it == ':' } > 1) return raw
        val lastColon = raw.lastIndexOf(':')
        if (lastColon == -1) return raw
        val possiblePort = raw.substring(lastColon + 1)
        // Strip only if the suffix looks like a port (all digits, ≤5 chars).
        return if (possiblePort.all { it.isDigit() } && possiblePort.length <= 5) {
            raw.substring(0, lastColon)
        } else {
            raw
        }
    }

    private fun isInCidr(addr: InetAddress, cidr: String): Boolean =
        runCatching {
            val parts = cidr.split("/")
            val network = InetAddress.getByName(parts[0])
            val prefix = parts.getOrNull(1)?.toInt() ?: 32
            isInCidrRange(addr, network, prefix)
        }.getOrDefault(false)

    // CIDR prefix matching: compares the first [prefix] bits of [addr] and [network].
    // fullBytes = prefix / 8 — complete bytes that must match exactly.
    // remainBits = prefix % 8 — leftover bits in the next byte.
    // For the partial byte: mask = (0xFF shl (8 - remainBits)) and 0xFF
    // e.g. /20 → fullBytes=2, remainBits=4, mask=0xF0 → top 4 bits of byte 2 compared.
    // IPv4 (4 bytes) vs IPv6 (16 bytes) size mismatch returns false immediately.
    private fun isInCidrRange(addr: InetAddress, network: InetAddress, prefix: Int): Boolean {
        val addrBytes = addr.address
        val netBytes = network.address
        if (addrBytes.size != netBytes.size) return false

        val fullBytes = prefix / 8
        val remainBits = prefix % 8

        for (i in 0 until fullBytes) {
            if (addrBytes[i] != netBytes[i]) return false
        }
        if (remainBits > 0 && fullBytes < addrBytes.size) {
            val mask = (0xFF shl (8 - remainBits)) and 0xFF
            if ((addrBytes[fullBytes].toInt() and mask) != (netBytes[fullBytes].toInt() and mask)) return false
        }
        return true
    }
}
