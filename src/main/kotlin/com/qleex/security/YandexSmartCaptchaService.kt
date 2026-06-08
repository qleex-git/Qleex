package com.qleex.security

import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.stereotype.Service
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient

/**
 * Yandex SmartCaptcha token verification.
 *
 * Verifies a frontend-issued SmartCaptcha response token against the
 * `/validate` API. Wired into [com.qleex.auth.AuthController] via
 * [CaptchaService] when `app.security.captcha.provider=YANDEX`.
 *
 * Failure modes (all mapped to a metric-labelled result):
 *   - **missing_token**: caller supplied a blank/null token → `false`. The
 *     frontend should never do this; if it does, refuse rather than skip.
 *   - **success**: SmartCaptcha returned `status="ok"`.
 *   - **failed**: SmartCaptcha returned `status="failed"` (bad/expired/replayed
 *     token). The `message` is logged at WARN for ops.
 *   - **error**: transport / parse error (SmartCaptcha unreachable, empty body)
 *     → `false`. Fail-closed, same posture as the Turnstile path.
 *
 * Unlike Turnstile, SmartCaptcha has no per-action token binding and no
 * hostname field to re-check here (the allowed-sites list is enforced by the
 * captcha resource itself in Yandex Cloud). `expectedAction` is accepted for
 * interface symmetry and is reflected only in the metric.
 *
 * Metric: `captcha.verify{provider=yandex,result=missing_token|success|failed|error}`.
 */
@Service
class YandexSmartCaptchaService(
    private val properties: YandexSmartCaptchaProperties,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(YandexSmartCaptchaService::class.java)

    private val restClient = RestClient.builder()
        .requestFactory(
            org.springframework.http.client.JdkClientHttpRequestFactory(
                java.net.http.HttpClient.newBuilder()
                    .connectTimeout(java.time.Duration.ofSeconds(3))
                    .build(),
            ).also { it.setReadTimeout(java.time.Duration.ofSeconds(5)) }
        )
        .build()

    fun verify(token: String?, clientIp: String?, expectedAction: String): Boolean {
        if (token.isNullOrBlank()) {
            count("missing_token")
            return false
        }

        return try {
            // POST form-encoded (NOT a GET with the secret in the query string —
            // that would leak the server key into access logs / proxies). The
            // SmartCaptcha /validate endpoint accepts both; we choose the safe one.
            val formData = LinkedMultiValueMap<String, String>().apply {
                // Trim absorbs the Lockbox-paste-with-newline footgun (same
                // hardening as the smsc.ru apikey + Turnstile secret).
                add("secret", properties.serverKey.trim())
                add("token", token)
                if (!clientIp.isNullOrBlank()) add("ip", clientIp)
            }
            val response = restClient.post()
                .uri(properties.validateUrl)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(formData)
                .retrieve()
                .body(ValidateResponse::class.java)

            if (response == null) {
                log.error("SmartCaptcha /validate returned null body — treating as transport error")
                count("error")
                return false
            }
            if (response.status != "ok") {
                log.warn("SmartCaptcha rejected token: status={}, message={}", response.status, response.message ?: "n/a")
                count("failed")
                return false
            }
            count("success")
            true
        } catch (e: InterruptedException) {
            // Honour cooperative cancellation — never swallow (mirrors TurnstileService).
            Thread.currentThread().interrupt()
            throw e
        } catch (e: Exception) {
            // SmartCaptcha unreachable / parse failure — fail-closed. A SmartCaptcha
            // outage manifests as user-visible "captcha failed"; the mitigation is
            // the CAPTCHA_PROVIDER=NONE kill-switch (see runbook).
            log.error("SmartCaptcha verification failed (transport): {}", e.message)
            count("error")
            false
        }
    }

    private fun count(result: String) {
        meterRegistry.counter("captcha.verify", "provider", "yandex", "result", result).increment()
    }

    /**
     * SmartCaptcha `/validate` response. `status` is `"ok"` on success,
     * `"failed"` otherwise; `message` carries a human-readable reason.
     */
    data class ValidateResponse(
        val status: String = "",
        val message: String? = null,
    )
}
