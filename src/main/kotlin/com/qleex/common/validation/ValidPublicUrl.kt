package com.qleex.common.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.net.InetAddress
import java.net.URI
import kotlin.reflect.KClass

@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [PublicUrlValidator::class])
annotation class ValidPublicUrl(
    val message: String = "must be a valid HTTPS URL hosted on an approved domain",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

@Component
class PublicUrlValidator(
    @Value("\${app.media.allowed-image-hosts}") rawHosts: String,
) : ConstraintValidator<ValidPublicUrl, String?> {

    private val allowedHosts: Set<String> = rawHosts
        .split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    init {
        check(allowedHosts.isNotEmpty()) {
            "app.media.allowed-image-hosts must not be empty — avatarUrl validation would reject all domain URLs"
        }
    }

    override fun isValid(value: String?, context: ConstraintValidatorContext): Boolean {
        if (value == null) return true
        val trimmed = value.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return false
        return try {
            val host = URI(trimmed).host?.lowercase() ?: return false
            if (isIpLiteral(host)) !isPrivateOrReserved(host)
            else allowedHosts.any { allowed -> host == allowed || host.endsWith(".$allowed") }
        } catch (_: Exception) {
            false
        }
    }

    // IPv6: URI.host strips brackets → "::1", not "[::1]". Check for ':'
    // IPv4: standard dotted notation
    private fun isIpLiteral(host: String): Boolean =
        host.contains(":") ||
        host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))

    private fun isPrivateOrReserved(host: String): Boolean {
        // No DNS lookup: InetAddress.getByName() is DNS-free for IP literals
        return try {
            val addr = InetAddress.getByName(host)
            addr.isLoopbackAddress ||   // 127.x, ::1
            addr.isSiteLocalAddress ||  // 10.x, 172.16-31.x, 192.168.x, fec0::/10
            addr.isLinkLocalAddress ||  // 169.254.x, fe80::/10
            addr.isMulticastAddress ||
            addr.isAnyLocalAddress ||
            isCgNat(addr) ||            // 100.64.0.0/10 — not covered by isSiteLocalAddress
            isUlaIpv6(addr)             // fc00::/7 (ULA) — not covered by isSiteLocalAddress in JVM
        } catch (_: Exception) {
            true // parse failed → reject
        }
    }

    // 100.64.0.0/10 — CGNAT (RFC 6598)
    private fun isCgNat(addr: InetAddress): Boolean {
        val b = addr.address
        return b.size == 4 &&
            (b[0].toInt() and 0xFF) == 100 &&
            (b[1].toInt() and 0xFF) in 64..127
    }

    // fc00::/7 — IPv6 Unique Local Address (RFC 4193)
    // JVM isSiteLocalAddress() only covers fec0::/10 (old RFC 3879), not fc00::/7
    private fun isUlaIpv6(addr: InetAddress): Boolean {
        val b = addr.address
        return b.size == 16 && (b[0].toInt() and 0xFE) == 0xFC  // fc:: and fd::
    }
}
