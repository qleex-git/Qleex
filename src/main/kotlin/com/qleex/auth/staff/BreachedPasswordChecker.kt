package com.qleex.auth.staff

import com.qleex.auth.StaffAuthProperties
import com.qleex.common.exception.BusinessRuleException
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.security.MessageDigest
import java.time.Duration

/**
 * Phase 3c — rejects staff passwords found in the Have I Been Pwned breach corpus, via the
 * k-anonymity range API: only the first 5 chars of the SHA-1 leave the server; the suffix is matched
 * locally, so the plaintext (and full hash) are never sent. Disabled by default
 * (`app.auth.staff.breach-check-enabled`). **Fail-open**: any API error/timeout skips the check so an
 * HIBP outage (or RU/Cloudflare reachability flake) never blocks a legitimate password change.
 */
@Component
class BreachedPasswordChecker(
    private val staffAuthProperties: StaffAuthProperties,
    private val meterRegistry: MeterRegistry,
    @Value("\${app.auth.staff.breach-check-url:https://api.pwnedpasswords.com/range/}") private val baseUrl: String,
) {
    private val log = LoggerFactory.getLogger(BreachedPasswordChecker::class.java)

    private val restClient = RestClient.builder()
        .requestFactory(
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
            ).also { it.setReadTimeout(Duration.ofSeconds(5)) },
        )
        .build()

    /** Overridable seam for tests — the real impl performs the HIBP range GET. */
    internal var rangeFetcher: (String) -> String? = { prefix ->
        restClient.get().uri(baseUrl + prefix).retrieve().body(String::class.java)
    }

    /** Throws [BusinessRuleException] when the password is known-breached. No-op when disabled / on API error. */
    fun check(rawPassword: String) {
        if (!staffAuthProperties.breachCheckEnabled) {
            count("disabled")
            return
        }
        val sha1 = sha1Hex(rawPassword)
        val prefix = sha1.take(5)
        val suffix = sha1.drop(5)
        val body = runCatching { rangeFetcher(prefix) }
            .onFailure {
                log.warn("HIBP range lookup failed (fail-open): {}", it.message)
                count("error")
            }
            .getOrNull() ?: return // fail-open: outage must not block a password change
        if (isBreached(body, suffix)) {
            count("rejected")
            meterRegistry.counter("auth.password.breach_rejected").increment() // plan-named alias for alerting
            throw BusinessRuleException("Этот пароль найден в известных утечках — выберите другой")
        }
        count("accepted")
    }

    private fun count(result: String) =
        meterRegistry.counter("auth.password.breach_check", "result", result).increment()

    companion object {
        /** SHA-1 of [s] as UPPERCASE hex (HIBP returns uppercase suffixes). */
        fun sha1Hex(s: String): String =
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02X".format(it) }

        /** Range body is `SUFFIX:count` per line; the password is breached if our suffix appears. */
        fun isBreached(rangeBody: String, suffix: String): Boolean =
            rangeBody.lineSequence().any { line ->
                line.substringBefore(':').trim().equals(suffix, ignoreCase = true)
            }
    }
}
