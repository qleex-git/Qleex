package com.qleex.notifications.push.transport

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.net.http.HttpClient
import java.time.Duration

/**
 * Shared JDK [HttpClient] for the native push transports (APNs / FCM / RuStore / HMS).
 *
 * HTTP/2 is mandatory for APNs and fine for the others. Redirects are disabled — every
 * native push endpoint is a fixed, trusted provider host, so a redirect could only ever
 * be an attack or a misconfiguration, never a legitimate hop.
 */
@Configuration
class NativePushHttpConfig {
    @Bean
    fun nativePushHttpClient(): HttpClient =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_2)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(10))
            .build()
}
