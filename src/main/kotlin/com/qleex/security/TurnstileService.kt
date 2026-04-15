package com.qleex.security

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.MediaType
import org.springframework.stereotype.Service
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient

@Service
class TurnstileService(
    @Value("\${app.security.turnstile.enabled:false}") private val enabled: Boolean,
    @Value("\${app.security.turnstile.secret-key:}") private val secretKey: String,
    @Value("\${app.security.turnstile.verify-url:https://challenges.cloudflare.com/turnstile/v0/siteverify}") private val verifyUrl: String,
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

    fun verify(token: String?, clientIp: String?): Boolean {
        if (!enabled) return true
        if (token.isNullOrBlank()) return false

        return try {
            val formData = LinkedMultiValueMap<String, String>().apply {
                add("secret", secretKey)
                add("response", token)
                if (!clientIp.isNullOrBlank()) add("remoteip", clientIp)
            }
            val response = restClient.post()
                .uri(verifyUrl)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(formData)
                .retrieve()
                .body(TurnstileResponse::class.java)
            response?.success == true
        } catch (e: Exception) {
            log.error("Turnstile verification failed: {}", e.message)
            false
        }
    }

    data class TurnstileResponse(val success: Boolean = false)
}
