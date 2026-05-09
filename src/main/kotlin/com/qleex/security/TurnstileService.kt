package com.qleex.security

import com.fasterxml.jackson.annotation.JsonProperty
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.stereotype.Service
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import java.util.UUID

/**
 * Cloudflare Turnstile token verification.
 *
 * Verifies a frontend-issued Turnstile response token against
 * Cloudflare's siteverify API. Wired into [com.qleex.auth.AuthController]
 * gated endpoints: every protected request comes with an
 * `X-Turnstile-Token` header which is forwarded here.
 *
 * Failure modes (all mapped to a [Result] case for metric labelling):
 *   - **disabled**: feature flag off → unconditional `true`. Used in
 *     local / test / e2e profiles.
 *   - **missing_token**: caller supplied a blank or null token →
 *     `false`. The frontend should never do this; if it does, we
 *     refuse rather than skip.
 *   - **success**: Cloudflare returned `success=true`.
 *   - **failed**: Cloudflare returned `success=false` (bad token,
 *     hostname mismatch, replay, etc). `error-codes` from the
 *     response are logged at WARN for ops debugging.
 *   - **error**: transport error (Cloudflare unreachable, parse
 *     failure). Treated as `false` — fail-closed.
 *
 * Metric: `turnstile.verify_total{result=disabled|missing_token|success|failed|error}`.
 */
@Service
class TurnstileService(
    private val properties: TurnstileProperties,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(TurnstileService::class.java)

    private val restClient = RestClient.builder()
        .requestFactory(
            org.springframework.http.client.JdkClientHttpRequestFactory(
                java.net.http.HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofSeconds(3))
                    .build(),
            ).also { it.setReadTimeout(java.time.Duration.ofSeconds(5)) }
        )
        .build()

    /**
     * Verifies a Turnstile token against Cloudflare's siteverify API and
     * (when configured) hardens with two server-side gates that Cloudflare's
     * docs explicitly require:
     *
     *  - **hostname allow-list** ([TurnstileProperties.expectedHostnames]):
     *    rejects tokens issued from any domain we don't operate. Closes
     *    the "phishing site clones our widget" attack — siteverify will
     *    happily return success=true on a relayed token, but the
     *    `hostname` field in the response betrays the rogue origin.
     *    Audit-2026-05-09 finding VB3.
     *
     *  - **action binding** ([expectedAction]): rejects tokens whose
     *    declared action does not match the endpoint that consumed them.
     *    Without this, a token issued on `register` could be replayed
     *    against `staff_login`. Audit-2026-05-09 finding VB4.
     *
     * `idempotency_key` is a UUID per call (Cloudflare-supported optional
     * field) so any future retry path won't earn us a `timeout-or-duplicate`
     * rejection on a legitimately-resent verification.
     */
    fun verify(token: String?, clientIp: String?, expectedAction: String): Boolean {
        if (!properties.enabled) {
            count("disabled")
            return true
        }
        if (token.isNullOrBlank()) {
            count("missing_token")
            return false
        }

        return try {
            val formData = LinkedMultiValueMap<String, String>().apply {
                // Trim absorbs Lockbox-paste-with-newline footgun (same hardening
                // we applied to smsc.ru's apikey). secretKey is otherwise
                // verbatim from the Cloudflare cabinet.
                add("secret", properties.secretKey.trim())
                add("response", token)
                if (!clientIp.isNullOrBlank()) add("remoteip", clientIp)
                // Per Cloudflare docs: if a verification is retried with a
                // different idempotency_key, Cloudflare permits the second
                // call and re-evaluates; without the key, retries return
                // `timeout-or-duplicate` and we'd treat that as a failure.
                add("idempotency_key", UUID.randomUUID().toString())
            }
            val response = restClient.post()
                .uri(properties.verifyUrl)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(formData)
                .retrieve()
                .body(TurnstileResponse::class.java)

            if (response?.success != true) {
                // Cloudflare returns useful debug info in `error-codes` —
                // log it so ops can distinguish "bad token" (user retry
                // OK) from "invalid-input-secret" (rotation needed) from
                // "hostname-mismatch" (whitelist needs update).
                log.warn(
                    "Turnstile rejected token: error_codes={}, hostname={}",
                    response?.errorCodes ?: emptyList<String>(),
                    response?.hostname ?: "n/a",
                )
                count("failed")
                return false
            }

            // VB3: hostname binding. Empty list = enforcement disabled
            // (dev / staging legitimately may not configure it). When
            // configured, exact-match against the response.hostname.
            if (properties.expectedHostnames.isNotEmpty() &&
                response.hostname !in properties.expectedHostnames
            ) {
                log.warn(
                    "Turnstile hostname mismatch: got={}, allowed={}",
                    response.hostname ?: "null",
                    properties.expectedHostnames,
                )
                count("hostname_mismatch")
                return false
            }

            // VB4: action binding. Caller passes the action it claims
            // the token was minted for; widgets are configured per-page
            // to embed an action string into the token. A mismatch means
            // the caller is trying to consume a token from a different
            // form / endpoint — refuse.
            if (response.action != expectedAction) {
                log.warn(
                    "Turnstile action mismatch: expected={}, got={}, hostname={}",
                    expectedAction,
                    response.action ?: "null",
                    response.hostname ?: "n/a",
                )
                count("action_mismatch")
                return false
            }

            count("success")
            true
        } catch (e: Exception) {
            // Cloudflare unreachable / parse failure — fail-closed. The
            // caller of TurnstileService treats false as "blocked", which
            // means a Cloudflare outage manifests as user-visible "captcha
            // failed". The mitigation is the TURNSTILE_ENABLED=false
            // toggle (see runbook).
            log.error("Turnstile verification failed (transport): {}", e.message)
            count("error")
            false
        }
    }

    private fun count(result: String) {
        meterRegistry.counter("turnstile.verify", "result", result).increment()
    }

    data class TurnstileResponse(
        val success: Boolean = false,
        @JsonProperty("error-codes") val errorCodes: List<String>? = null,
        @JsonProperty("challenge_ts") val challengeTs: String? = null,
        val hostname: String? = null,
        val action: String? = null,
        val cdata: String? = null,
    )
}
