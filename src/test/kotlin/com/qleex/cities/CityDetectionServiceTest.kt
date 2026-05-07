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
        whenever(ipResolver.resolve(r)).thenReturn(ip)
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
    fun `geoname id 0 (Nginx default for miss) is treated as fallback`() {
        // Nginx geoip2 module sets `0` when the .mmdb lookup misses — we
        // must NOT pass that to CityRegistry.findByGeonameId or we risk a
        // false-positive match on whichever record happens to map to 0.
        val request = req(geonameId = 0L)
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(request)

        assertEquals(Source.FALLBACK, result.source)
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
        whenever(ipResolver.resolve(r)).thenThrow(RuntimeException("malformed XFF"))
        whenever(r.getHeader(CityDetectionService.GEONAME_HEADER)).thenReturn("524901")

        val result = service.detect(r)

        // No cache lookup attempted, but GeoIP header still parsed.
        assertEquals("moscow", result.cityId)
        assertEquals(Source.GEOIP, result.source)
    }
}
