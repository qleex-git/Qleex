package com.qleex.storage

import io.github.resilience4j.bulkhead.annotation.Bulkhead
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker
import io.github.resilience4j.retry.annotation.Retry
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration

/**
 * Yandex Cloud CDN cache purge.
 *
 * After deleting a media object from Object Storage we still see the
 * stale variant served from CDN edges (TTL up to 24h depending on
 * cache-control). Calling the purge API drops the object from every
 * edge in <60 seconds.
 *
 * Auth: IAM token (short-lived, ~12h). The deploy injects
 * `YC_CDN_IAM_TOKEN` via env var, refreshed by an external sidecar
 * (Yandex's `instance-metadata` service when running on a VM). For
 * local dev / staging the same token works as long as it's valid.
 *
 * @ConditionalOnProperty: bean only registers when
 * `app.cdn.yandex.enabled=true`. In dev / pre-launch the bean isn't
 * created and callers fall back to the no-op stub
 * (NoopCdnPurgeClient registered as primary in the same package).
 *
 * Resilience: full Resilience4j chain reuses the `s3` instance — same
 * upstream domain (Yandex Cloud), correlated failure modes. A trip on
 * S3 already signals "Yandex is sad", no point measuring twice.
 */
@Component
@ConditionalOnProperty("app.cdn.yandex.enabled", havingValue = "true")
class YandexCdnPurgeClient(
    private val meterRegistry: MeterRegistry,
    @Value("\${app.cdn.yandex.resource-id}") private val resourceId: String,
    @Value("\${app.cdn.yandex.iam-token:\${YC_CDN_IAM_TOKEN:}}") private val iamToken: String,
    @Value("\${app.cdn.yandex.api-base:https://cdn.api.cloud.yandex.net/cdn/v1}") apiBase: String,
) : CdnPurgeClient {

    private val log = LoggerFactory.getLogger(YandexCdnPurgeClient::class.java)

    private val restClient: RestClient = RestClient.builder()
        .baseUrl(apiBase)
        .requestFactory(
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
            ).also { it.setReadTimeout(Duration.ofSeconds(15)) }
        )
        .build()

    /**
     * Purge a list of object paths from the CDN cache. Paths are
     * absolute under the bucket root, e.g. `/portfolio/<masterId>/<photoId>.jpg`.
     *
     * Yandex CDN accepts up to 100 paths per call; callers fanning out
     * larger sets must batch.
     */
    @CircuitBreaker(name = "s3")
    @Bulkhead(name = "s3")
    @Retry(name = "smtp") // re-using a retry instance with exp backoff; CDN is non-critical
    override fun purge(paths: List<String>) {
        if (paths.isEmpty()) return
        require(paths.size <= 100) { "Yandex CDN purge accepts ≤100 paths/call (got ${paths.size})" }

        if (iamToken.isBlank()) {
            log.warn("CDN purge skipped: IAM token not configured (YC_CDN_IAM_TOKEN). {} paths leaked stale.", paths.size)
            meterRegistry.counter("cdn.purge", "result", "skipped").increment()
            return
        }

        val body = mapOf("paths" to paths)

        try {
            restClient.post()
                .uri("/cache/{resourceId}/purge", resourceId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer $iamToken")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toBodilessEntity()
            meterRegistry.counter("cdn.purge", "result", "ok").increment(paths.size.toDouble())
            log.debug("CDN purge ok: {} paths", paths.size)
        } catch (e: Exception) {
            // Don't escalate — purge failure means stale-cache, not lost data.
            // The CB will count this against the s3 instance failure rate.
            meterRegistry.counter("cdn.purge", "result", "failed").increment()
            log.warn("CDN purge failed for {} paths: {}", paths.size, e.message)
            throw e // rethrow for CB observability; caller wraps in runCatching
        }
    }
}
