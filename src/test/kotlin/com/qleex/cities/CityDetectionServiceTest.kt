package com.qleex.cities

import com.qleex.cities.dto.CityDetectionResultDto.Confidence
import com.qleex.cities.dto.CityDetectionResultDto.Source
import com.qleex.security.ClientIpResolver
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import java.time.Duration

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CityDetectionServiceTest {

    private val ipResolver: ClientIpResolver = mock()
    private val redisTemplate: StringRedisTemplate = mock()
    private val valueOps: ValueOperations<String, String> = mock()
    private val meterRegistry = SimpleMeterRegistry()

    init {
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
    }

    private val service = CityDetectionService(ipResolver, redisTemplate, meterRegistry)

    private fun req(geonameId: Long?, ip: String = "203.0.113.10"): HttpServletRequest {
        val r: HttpServletRequest = mock()
        // Default: no internal trust marker — fall through to ipResolver.resolve.
        whenever(r.remoteAddr).thenReturn("203.0.113.10")
        whenever(ipResolver.isTrustedProxy(any())).thenReturn(false)
        whenever(r.getHeader(CityDetectionService.QLEEX_GEO_IP_HEADER)).thenReturn(null)
        whenever(ipResolver.resolve(r)).thenReturn(ip)
        // CityDetectionService delegates to resolveAllowingHeader; for no-trust
        // path it should fall through to ipResolver.resolve (mocked above).
        whenever(ipResolver.resolveAllowingHeader(eq(r), any())).thenReturn(ip)
        whenever(r.getHeader(CityDetectionService.GEONAME_HEADER)).thenReturn(geonameId?.toString())
        return r
    }

    @Test
    fun `GEOIP path resolves Moscow from geoname id 524901 and writes cache`() {
        val request = req(524901L, ip = "5.16.16.16")
        // Cache miss path.
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(request)

        assertEquals("moscow", result.cityId)
        assertEquals(Source.GEOIP, result.source)
        assertEquals(Confidence.HIGH, result.confidence)
        // SHA-256 hash of "5.16.16.16" prefixed with "geo:" — verify cache key shape rather than exact bytes.
        verify(valueOps).set(
            org.mockito.kotlin.argThat { startsWith("geo:") && length == 64 + 4 },
            eq("moscow"),
            eq(Duration.ofHours(24)),
        )
    }

    @Test
    fun `cache hit short-circuits — no GeoIP header read needed`() {
        val request = req(geonameId = null, ip = "8.8.8.8")
        whenever(valueOps.get(any<String>())).thenReturn("spb")

        val result = service.detect(request)

        assertEquals("spb", result.cityId)
        assertEquals(Source.CACHE, result.source)
        assertEquals(Confidence.HIGH, result.confidence)
        // No write — cache hit shouldn't refresh TTL.
        verify(valueOps, org.mockito.kotlin.never()).set(any<String>(), any(), any<Duration>())
    }

    @Test
    fun `unknown geoname id falls back to Moscow`() {
        val request = req(geonameId = 999_999_999L)
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(request)

        assertEquals("moscow", result.cityId)
        assertEquals(Source.FALLBACK, result.source)
        assertEquals(Confidence.LOW, result.confidence)
    }

    @Test
    fun `missing geoname header (Nginx geoip2 disabled) falls back to Moscow`() {
        val request = req(geonameId = null)
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(request)

        assertEquals("moscow", result.cityId)
        assertEquals(Source.FALLBACK, result.source)
    }

    @Test
    fun `geoname id 0 (Nginx default for miss) is treated as fallback with geoip_miss reason`() {
        // Nginx geoip2 module sets `0` when the .mmdb lookup misses — we
        // must NOT pass that to CityRegistry.findByGeonameId or we risk a
        // false-positive match on whichever record happens to map to 0.
        // Distinct metric reason from "no header at all" so ops can tell
        // "module not loaded" from "IP not in database".
        val request = req(geonameId = 0L)
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(request)

        assertEquals(Source.FALLBACK, result.source)
        val miss = meterRegistry.find("geo_detection_total")
            .tag("outcome", "fallback")
            .tag("reason", "geoip_miss")
            .counter()
        assertEquals(1.0, miss?.count())
    }

    @Test
    fun `Redis read failure does not fail the request — proceeds to GeoIP`() {
        val request = req(geonameId = 498817L) // SPb
        whenever(valueOps.get(any<String>())).thenThrow(RuntimeException("redis down"))

        val result = service.detect(request)

        assertEquals("spb", result.cityId)
        assertEquals(Source.GEOIP, result.source)
    }

    @Test
    fun `Redis write failure on cache-set is swallowed`() {
        val request = req(geonameId = 524901L)
        whenever(valueOps.get(any<String>())).thenReturn(null)
        whenever(valueOps.set(any<String>(), any(), any<Duration>()))
            .thenThrow(RuntimeException("redis down"))

        // Should not throw — write failure is best-effort.
        val result = service.detect(request)

        assertEquals("moscow", result.cityId)
        assertEquals(Source.GEOIP, result.source)
    }

    @Test
    fun `IP resolver failure does not fail the request`() {
        val r: HttpServletRequest = mock()
        whenever(r.remoteAddr).thenReturn("203.0.113.10")
        whenever(ipResolver.isTrustedProxy(any())).thenReturn(false)
        whenever(ipResolver.resolveAllowingHeader(eq(r), any()))
            .thenThrow(RuntimeException("malformed XFF"))
        whenever(r.getHeader(CityDetectionService.GEONAME_HEADER)).thenReturn("524901")

        val result = service.detect(r)

        // No cache lookup attempted, but GeoIP header still parsed.
        assertEquals("moscow", result.cityId)
        assertEquals(Source.GEOIP, result.source)
    }

    @Test
    fun `X-Qleex-Geo-IP header is trusted only from a trusted proxy connection`() {
        // Internal Next.js middleware connection (loopback, trusted proxy):
        // resolveAllowingHeader returns the header value as the keying IP.
        val r: HttpServletRequest = mock()
        whenever(r.remoteAddr).thenReturn("127.0.0.1")
        whenever(ipResolver.isTrustedProxy("127.0.0.1")).thenReturn(true)
        whenever(ipResolver.resolveAllowingHeader(eq(r), eq(CityDetectionService.QLEEX_GEO_IP_HEADER)))
            .thenReturn("8.8.8.8")
        whenever(r.getHeader(CityDetectionService.GEONAME_HEADER)).thenReturn("524901")
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(r)

        assertEquals("moscow", result.cityId)
        // Cache key is keyed on the trusted internal IP, not on the loopback
        // peer (otherwise every internal call would share one cache entry).
        verify(valueOps).set(
            org.mockito.kotlin.argThat<String> { startsWith("geo:") && length == 64 + 4 },
            eq("moscow"),
            eq(Duration.ofHours(24)),
        )
    }

    @Test
    fun `X-Qleex-Geo-IP from external (non-trusted) connection is ignored`() {
        // External attacker sends X-Qleex-Geo-IP directly: resolveAllowingHeader
        // ignores the header and returns the connection IP instead.
        val r: HttpServletRequest = mock()
        whenever(r.remoteAddr).thenReturn("198.51.100.5") // public IP
        whenever(ipResolver.isTrustedProxy("198.51.100.5")).thenReturn(false)
        whenever(ipResolver.resolveAllowingHeader(eq(r), any()))
            .thenReturn("198.51.100.5")
        whenever(r.getHeader(CityDetectionService.GEONAME_HEADER)).thenReturn("524901")
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(r)

        assertEquals("moscow", result.cityId)
        assertEquals(Source.GEOIP, result.source)
        verify(ipResolver).resolveAllowingHeader(eq(r), eq(CityDetectionService.QLEEX_GEO_IP_HEADER))
    }
}
