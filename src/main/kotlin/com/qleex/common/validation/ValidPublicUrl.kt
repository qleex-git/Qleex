package com.qleex.common.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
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
    // The Object Storage bucket our own media lives in. Used to scope the
    // storage.yandexcloud.net path guard to the real bucket instead of a
    // hardcoded literal — bucket names follow `qleex-${env}-${purpose}`
    // (qleex-prod-media / qleex-staging-media / qleex for local MinIO).
    @Value("\${app.storage.bucket:}") rawBucket: String,
) : ConstraintValidator<ValidPublicUrl, String?> {

    private val allowedHosts: Set<String> = rawHosts
        .split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

    // Required path prefix for storage.yandexcloud.net URLs, e.g. "/qleex-prod-media/".
    // Blank when no bucket is configured → storage.yandexcloud.net URLs are then
    // rejected outright (can't prove they point at our bucket).
    private val storageBucketPrefix: String = rawBucket.trim()
        .let { if (it.isEmpty()) "" else "/$it/" }

    init {
        check(allowedHosts.isNotEmpty()) {
            "app.media.allowed-image-hosts must not be empty — avatarUrl validation would reject all domain URLs"
        }
    }

    // avatarUrl policy:
    // 1. Absolute, non-opaque URI with scheme "https" (case-insensitive)
    // 2. No userInfo (blocks credential injection: user:pass@host)
    // 3. No fragment (#) — meaningless for avatar URLs, potential injection vector
    // 4. Port: -1 (default) or 443 only
    // 5. Host must not be an IP literal (all IPv4 and IPv6 literals rejected)
    // 6. IDN normalised via toASCII (blocks unicode homoglyph attacks)
    // 7. Host must match allowlist exactly or be a subdomain thereof
    // 8. storage.yandexcloud.net (if allowlisted): only the configured bucket
    //    prefix (app.storage.bucket) — defence-in-depth against open-bucket abuse
    override fun isValid(value: String?, ctx: ConstraintValidatorContext): Boolean {
        if (value == null) return true
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return false
        return try {
            val uri = URI(trimmed)
            if (!uri.isAbsolute || uri.isOpaque) return false
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (uri.rawUserInfo != null) return false                       // блокируем user:pass@host
            if (uri.rawFragment != null) return false                       // fragment не нужен
            val host = normalizeHost(uri.host ?: return false) ?: return false
            val port = uri.port
            if (port != -1 && port != 443) return false                    // только default HTTPS
            if (isIpLiteral(host)) return false                            // все IP literals запрещены
            // Yandex bucket guard (defence-in-depth если домен в allowlist): the
            // path must point at OUR configured bucket. No bucket configured →
            // reject any storage.yandexcloud.net URL outright.
            if (host == "storage.yandexcloud.net" &&
                (storageBucketPrefix.isEmpty() || !uri.path.startsWith(storageBucketPrefix))
            ) {
                return false
            }
            allowedHosts.any { allowed -> host == allowed || host.endsWith(".$allowed") }
        } catch (_: Exception) { false }
    }

    // IDN.toASCII: защита от Unicode-омоглифов (сdn.qleex.com с кириллицей → punycode → allowlist не матчит).
    // Trailing dot нормализуется (cdn.qleex.com. → cdn.qleex.com).
    private fun normalizeHost(raw: String): String? {
        val ascii = try { java.net.IDN.toASCII(raw) } catch (_: IllegalArgumentException) { return null }
        val normalized = ascii.lowercase().trimEnd('.')
        return normalized.ifBlank { null }
    }

    // IPv6: URI.host strips brackets → "::1", not "[::1]". Check for ':'
    // IPv4: standard dotted notation.
    // Intentionally pragmatic — syntactic check, not semantic. Any "IP-like" string is blocked;
    // this is safer than trying to enumerate all reserved ranges.
    private fun isIpLiteral(host: String): Boolean =
        host.contains(":") ||
            host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))
}
