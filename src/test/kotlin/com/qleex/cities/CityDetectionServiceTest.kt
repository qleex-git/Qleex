package com.qleex.cities

import com.qleex.cities.dto.CityDetectionResultDto.Confidence
import com.qleex.cities.dto.CityDetectionResultDto.Source
import com.qleex.cities.sypexgeo.GeoIpResolver
import com.qleex.cities.sypexgeo.HmacIpHasher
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
    private val geoIpResolver: GeoIpResolver = mock()
    private val hmacIpHasher: HmacIpHasher = mock()

    init {
        whenever(redisTemplate.opsForValue()).thenReturn(valueOps)
        // Deterministic versioned cache key shape used by service for redis lookups.
        whenever(hmacIpHasher.key(any())).thenAnswer { inv ->
            "geo:v0:${inv.arguments[0].toString().hashCode().toString(16).padStart(8, '0').take(32)}"
        }
    }

    private val service = CityDetectionService(
        ipResolver, redisTemplate, meterRegistry, geoIpResolver, hmacIpHasher,
    )

    /** Build a request with a stubbed IP resolution + a [GeoIpResolver] verdict. */
    private fun req(
        resolution: GeoIpResolver.Resolution,
        ip: String = "203.0.113.10",
    ): HttpServletRequest {
        val r: HttpServletRequest = mock()
        whenever(r.remoteAddr).thenReturn("203.0.113.10")
        whenever(ipResolver.isTrustedProxy(any())).thenReturn(false)
        whenever(ipResolver.resolveAllowingHeader(eq(r), any())).thenReturn(ip)
        whenever(geoIpResolver.resolve(eq(ip), eq(r))).thenReturn(resolution)
        return r
    }

    @Test
    fun `GEOIP path resolves Moscow from header geoname id and writes cache`() {
        val request = req(GeoIpResolver.Resolution.FromHeader(524901L), ip = "5.16.16.16")
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(request)

        assertEquals("moscow", result.cityId)
        assertEquals(Source.GEOIP, result.source)
        assertEquals(Confidence.HIGH, result.confidence)
        verify(valueOps).set(
            org.mockito.kotlin.argThat { startsWith("geo:") },
            eq("moscow"),
            eq(Duration.ofHours(24)),
        )
    }

    @Test
    fun `GEOIP path resolves Moscow from sypexgeo lookup (Phase 2 or 3)`() {
        val request = req(GeoIpResolver.Resolution.FromSypexGeo(524901L), ip = "5.16.16.16")
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(request)

        assertEquals("moscow", result.cityId)
        assertEquals(Source.GEOIP, result.source)
        assertEquals(Confidence.HIGH, result.confidence)
        // Source label should be "sypexgeo" on the geoip_hit metric
        val sxCounter = meterRegistry.find("geo_detection_total")
            .tag("outcome", "geoip_hit")
            .tag("source", "sypexgeo")
            .counter()
        assertEquals(1.0, sxCounter?.count())
    }

    @Test
    fun `cache hit short-circuits resolver`() {
        val request = req(GeoIpResolver.Resolution.Missed("dont-care"), ip = "8.8.8.8")
        whenever(valueOps.get(any<String>())).thenReturn("spb")

        val result = service.detect(request)

        assertEquals("spb", result.cityId)
        assertEquals(Source.CACHE, result.source)
        assertEquals(Confidence.HIGH, result.confidence)
        verify(valueOps, org.mockito.kotlin.never()).set(any<String>(), any(), any<Duration>())
        verify(geoIpResolver, org.mockito.kotlin.never()).resolve(any(), any())
    }

    @Test
    fun `unknown geoname id from header path falls back to Moscow`() {
        val request = req(GeoIpResolver.Resolution.FromHeader(999_999_999L))
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(request)

        assertEquals("moscow", result.cityId)
        assertEquals(Source.FALLBACK, result.source)
        assertEquals(Confidence.LOW, result.confidence)
        val unknownCounter = meterRegistry.find("geo_detection_total")
            .tag("outcome", "fallback")
            .tag("reason", "unknown_geoname_999999999")
            .counter()
        assertEquals(1.0, unknownCounter?.count())
    }

    @Test
    fun `Missed resolution falls back with provided reason`() {
        val request = req(GeoIpResolver.Resolution.Missed("no_geoip_header"))
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(request)

        assertEquals("moscow", result.cityId)
        assertEquals(Source.FALLBACK, result.source)
        val miss = meterRegistry.find("geo_detection_total")
            .tag("outcome", "fallback")
            .tag("reason", "no_geoip_header")
            .counter()
        assertEquals(1.0, miss?.count())
    }

    @Test
    fun `geoip_miss reason flows from sypexgeo miss`() {
        val request = req(GeoIpResolver.Resolution.Missed("sypexgeo_miss"))
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(request)

        assertEquals(Source.FALLBACK, result.source)
        val miss = meterRegistry.find("geo_detection_total")
            .tag("outcome", "fallback")
            .tag("reason", "sypexgeo_miss")
            .counter()
        assertEquals(1.0, miss?.count())
    }

    @Test
    fun `Redis read failure does not fail the request — proceeds to GeoIP`() {
        val request = req(GeoIpResolver.Resolution.FromHeader(498817L)) // SPb
        whenever(valueOps.get(any<String>())).thenThrow(RuntimeException("redis down"))

        val result = service.detect(request)

        assertEquals("spb", result.cityId)
        assertEquals(Source.GEOIP, result.source)
    }

    @Test
    fun `Redis write failure on cache-set is swallowed`() {
        val request = req(GeoIpResolver.Resolution.FromHeader(524901L))
        whenever(valueOps.get(any<String>())).thenReturn(null)
        whenever(valueOps.set(any<String>(), any(), any<Duration>()))
            .thenThrow(RuntimeException("redis down"))

        val result = service.detect(request)

        assertEquals("moscow", result.cityId)
        assertEquals(Source.GEOIP, result.source)
    }

    @Test
    fun `IP resolver failure does not fail the request`() {
        val r: HttpServletRequest = mock()
        whenever(r.remoteAddr).thenReturn("203.0.113.10")
        whenever(ipResolver.resolveAllowingHeader(eq(r), any()))
            .thenThrow(RuntimeException("malformed XFF"))

        val result = service.detect(r)

        // ip resolution failed → falls back without crashing the request
        assertEquals("moscow", result.cityId)
        assertEquals(Source.FALLBACK, result.source)
    }

    @Test
    fun `X-Qleex-Geo-IP from a trusted proxy is honored as the keying IP`() {
        val r: HttpServletRequest = mock()
        whenever(r.remoteAddr).thenReturn("127.0.0.1")
        whenever(ipResolver.isTrustedProxy("127.0.0.1")).thenReturn(true)
        whenever(ipResolver.resolveAllowingHeader(eq(r), eq(CityDetectionService.QLEEX_GEO_IP_HEADER)))
            .thenReturn("8.8.8.8")
        whenever(geoIpResolver.resolve(eq("8.8.8.8"), eq(r)))
            .thenReturn(GeoIpResolver.Resolution.FromHeader(524901L))
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(r)

        assertEquals("moscow", result.cityId)
        // Cache key derived from the trusted internal IP, not the loopback peer
        verify(hmacIpHasher).key("8.8.8.8")
    }

    @Test
    fun `X-Qleex-Geo-IP from external (non-trusted) connection is ignored`() {
        // ClientIpResolver returns the connection IP (not the spoofed header).
        val r: HttpServletRequest = mock()
        whenever(r.remoteAddr).thenReturn("198.51.100.5")
        whenever(ipResolver.isTrustedProxy("198.51.100.5")).thenReturn(false)
        whenever(ipResolver.resolveAllowingHeader(eq(r), any())).thenReturn("198.51.100.5")
        whenever(geoIpResolver.resolve(eq("198.51.100.5"), eq(r)))
            .thenReturn(GeoIpResolver.Resolution.FromHeader(524901L))
        whenever(valueOps.get(any<String>())).thenReturn(null)

        val result = service.detect(r)

        assertEquals("moscow", result.cityId)
        assertEquals(Source.GEOIP, result.source)
        verify(ipResolver).resolveAllowingHeader(eq(r), eq(CityDetectionService.QLEEX_GEO_IP_HEADER))
        verify(hmacIpHasher).key("198.51.100.5")
    }
}
