package com.qleex.cities.sypexgeo

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.ObjectProvider

class GeoIpResolverTest {

    private lateinit var registry: SimpleMeterRegistry
    private val request: HttpServletRequest = mock()
    private val sypexGeo: SypexGeoDatabase = mock()
    private val provider: ObjectProvider<SypexGeoDatabase> = mock()

    @BeforeEach
    fun setup() {
        registry = SimpleMeterRegistry()
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn(null)
    }

    private fun newResolver(providerName: String, sxAvailable: Boolean = true): GeoIpResolver {
        whenever(provider.ifAvailable).thenReturn(if (sxAvailable) sypexGeo else null)
        return GeoIpResolver(GeoIpProperties(provider = providerName), provider, registry)
    }

    @Test
    fun `provider header returns FromHeader when nginx set X-Geo-City-GeonameId`() {
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn("524901")
        whenever(sypexGeo.lookup(any())).thenReturn(SypexGeoDatabase.LookupResult.Hit(524901L))
        val resolver = newResolver("header")

        val result = resolver.resolve("5.16.16.16", request)

        assertEquals(GeoIpResolver.Resolution.FromHeader(524901L), result)
    }

    @Test
    fun `provider header runs shadow lookup and emits parity match`() {
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn("524901")
        whenever(sypexGeo.lookup(any())).thenReturn(SypexGeoDatabase.LookupResult.Hit(524901L))
        val resolver = newResolver("header")

        resolver.resolve("5.16.16.16", request)

        val parityCounters = registry.find("geo_detection_parity_total").counters()
        assertTrue(parityCounters.isNotEmpty(), "parity counter must be emitted")
        assertEquals("match", parityCounters.first().id.getTag("result"))
    }

    @Test
    fun `provider header emits mismatch_geoname when sxgeo and header disagree`() {
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn("524901")  // Moscow
        whenever(sypexGeo.lookup(any())).thenReturn(SypexGeoDatabase.LookupResult.Hit(498817L))  // SPb
        val resolver = newResolver("header")

        resolver.resolve("5.16.16.16", request)

        val tag = registry.find("geo_detection_parity_total").counters().first().id.getTag("result")
        assertEquals("mismatch_geoname", tag)
    }

    @Test
    fun `provider header emits sxgeo_only when header missing but sxgeo hits`() {
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn(null)
        whenever(sypexGeo.lookup(any())).thenReturn(SypexGeoDatabase.LookupResult.Hit(524901L))
        val resolver = newResolver("header")

        resolver.resolve("5.16.16.16", request)

        val tag = registry.find("geo_detection_parity_total").counters().first().id.getTag("result")
        assertEquals("sxgeo_only", tag)
    }

    @Test
    fun `provider header skips shadow when sxgeo unavailable`() {
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn("524901")
        val resolver = newResolver("header", sxAvailable = false)

        resolver.resolve("5.16.16.16", request)

        assertTrue(registry.find("geo_detection_parity_total").counters().isEmpty())
    }

    @Test
    fun `provider sypexgeo uses backend lookup and ignores header`() {
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn("999999999")  // header would be wrong
        whenever(sypexGeo.lookup("5.16.16.16")).thenReturn(SypexGeoDatabase.LookupResult.Hit(524901L))
        val resolver = newResolver("sypexgeo")

        val result = resolver.resolve("5.16.16.16", request)

        assertEquals(GeoIpResolver.Resolution.FromSypexGeo(524901L), result)
        verify(sypexGeo).lookup("5.16.16.16")
    }

    @Test
    fun `provider auto returns sypexgeo hit when available`() {
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn(null)
        whenever(sypexGeo.lookup("5.16.16.16")).thenReturn(SypexGeoDatabase.LookupResult.Hit(524901L))
        val resolver = newResolver("auto")

        val result = resolver.resolve("5.16.16.16", request)

        assertEquals(GeoIpResolver.Resolution.FromSypexGeo(524901L), result)
    }

    @Test
    fun `provider auto falls back to header on sypexgeo miss`() {
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn("524901")
        whenever(sypexGeo.lookup(any())).thenReturn(SypexGeoDatabase.LookupResult.Miss)
        val resolver = newResolver("auto")

        val result = resolver.resolve("5.16.16.16", request)

        assertEquals(GeoIpResolver.Resolution.FromHeader(524901L), result)
    }

    @Test
    fun `provider auto returns Missed when both sources fail`() {
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn(null)
        whenever(sypexGeo.lookup(any())).thenReturn(SypexGeoDatabase.LookupResult.Miss)
        val resolver = newResolver("auto")

        val result = resolver.resolve("5.16.16.16", request)

        assertTrue(result is GeoIpResolver.Resolution.Missed, "Expected Missed, got $result")
    }

    @Test
    fun `header returns Missed with no_geoip_header reason when absent`() {
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn(null)
        val resolver = newResolver("header", sxAvailable = false)

        val result = resolver.resolve("5.16.16.16", request)

        assertEquals(GeoIpResolver.Resolution.Missed("no_geoip_header"), result)
    }

    @Test
    fun `header returns Missed with geoip_miss when nginx sentinel zero`() {
        whenever(request.getHeader(GeoIpResolver.GEONAME_HEADER)).thenReturn("0")
        val resolver = newResolver("header", sxAvailable = false)

        val result = resolver.resolve("5.16.16.16", request)

        assertEquals(GeoIpResolver.Resolution.Missed("geoip_miss"), result)
    }

    @Test
    fun `provider unknown returns Missed`() {
        val resolver = newResolver("garbage")
        val result = resolver.resolve("5.16.16.16", request)
        assertTrue(result is GeoIpResolver.Resolution.Missed)
        assertEquals("provider_unknown", (result as GeoIpResolver.Resolution.Missed).reason)
    }
}
