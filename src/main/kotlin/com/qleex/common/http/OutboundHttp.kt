package com.qleex.common.http

import org.springframework.http.client.JdkClientHttpRequestFactory
import java.net.http.HttpClient
import java.time.Duration

/** Connect + read timeouts for an outbound HTTP integration. */
data class OutboundTimeouts(val connect: Duration, val read: Duration) {
    companion object {
        /**
         * Inline checks on a user's request path (captcha verify, breached-password
         * lookup): fail fast, the caller has a fallback. One definition so a tightening
         * after an incident can't leave a copy behind.
         */
        val INLINE_CHECK = OutboundTimeouts(connect = Duration.ofSeconds(3), read = Duration.ofSeconds(5))
    }
}

/** JDK-HttpClient request factory with both timeouts set — the shape every RestClient here uses. */
fun jdkRequestFactory(timeouts: OutboundTimeouts): JdkClientHttpRequestFactory =
    JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeouts.connect).build())
        .also { it.setReadTimeout(timeouts.read) }

fun jdkRequestFactory(connect: Duration, read: Duration): JdkClientHttpRequestFactory =
    jdkRequestFactory(OutboundTimeouts(connect, read))
