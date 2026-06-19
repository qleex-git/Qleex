package com.qleex.location

import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig
import com.qleex.masters.enums.PrecisionLevel
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class AddressGeocodingServiceTest {

    private lateinit var wireMock: WireMockServer
    private lateinit var meter: SimpleMeterRegistry
    private val clock: Clock = Clock.fixed(Instant.parse("2026-06-18T10:00:00Z"), ZoneOffset.UTC)

    @BeforeEach
    fun setUp() {
        wireMock = WireMockServer(wireMockConfig().dynamicPort())
        wireMock.start()
        meter = SimpleMeterRegistry()
    }

    @AfterEach
    fun tearDown() = wireMock.stop()

    /** Service whose endpoint points at WireMock; Redis stubbed for unlimited budget. */
    private fun service(
        enabled: Boolean = true,
        token: String? = "test-token",
        dailyCap: Int = 0,
        redis: StringRedisTemplate = mock(),
    ): AddressGeocodingService {
        val props = AddressGeocodingProperties(
            enabled = enabled,
            token = token,
            suggestEndpoint = "${wireMock.baseUrl()}/suggest",
            dailyCap = dailyCap,
        )
        return AddressGeocodingService(props, ObjectMapper(), redis, meter, clock)
    }

    private fun stub(status: Int, body: String) {
        wireMock.stubFor(
            post(urlEqualTo("/suggest")).willReturn(
                aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body),
            ),
        )
    }

    private fun suggestion(geoLat: String?, geoLon: String?, qc: String?, fias: String = "f-1", kladr: String = "k-1"): String {
        val data = buildString {
            append("{")
            if (geoLat != null) append("\"geo_lat\":\"$geoLat\",")
            if (geoLon != null) append("\"geo_lon\":\"$geoLon\",")
            if (qc != null) append("\"qc_geo\":\"$qc\",")
            append("\"fias_id\":\"$fias\",\"kladr_id\":\"$kladr\"")
            append("}")
        }
        return """{"suggestions":[{"value":"г Москва","data":$data}]}"""
    }

    @Test
    fun `qc_geo 0 maps to EXACT with coords and ids`() {
        stub(200, suggestion("55.7558", "37.6173", "0"))
        val r = service().geocode("мск тверская 1")
        assertEquals(55.7558, r?.latitude)
        assertEquals(37.6173, r?.longitude)
        assertEquals(PrecisionLevel.EXACT, r?.precisionLevel)
        assertEquals("f-1", r?.fiasId)
        assertEquals("k-1", r?.kladrId)
        assertEquals(1.0, r?.confidence)
    }

    @Test
    fun `qc_geo 2 maps to GENERALIZED`() {
        stub(200, suggestion("55.7", "37.6", "2"))
        assertEquals(PrecisionLevel.GENERALIZED, service().geocode("ул ленина").precisionLevelOrNull())
    }

    @Test
    fun `qc_geo 4 city-centroid maps to AREA (never overstated as exact)`() {
        stub(200, suggestion("55.7", "37.6", "4"))
        assertEquals(PrecisionLevel.AREA, service().geocode("чебоксары").precisionLevelOrNull())
    }

    @Test
    fun `qc_geo 5 means coordinates undetermined - returns null`() {
        stub(200, suggestion("55.7", "37.6", "5"))
        assertNull(service().geocode("где-то"))
    }

    @Test
    fun `missing geo fields returns null`() {
        stub(200, suggestion(null, null, "0"))
        assertNull(service().geocode("nothing"))
    }

    @Test
    fun `403 (bad token or quota) returns null without throwing`() {
        stub(403, "forbidden")
        assertNull(service().geocode("any"))
    }

    @Test
    fun `5xx returns null without throwing`() {
        stub(500, "boom")
        assertNull(service().geocode("any"))
    }

    @Test
    fun `malformed json returns null`() {
        stub(200, "not-json{")
        assertNull(service().geocode("any"))
    }

    @Test
    fun `disabled makes zero HTTP calls`() {
        stub(200, suggestion("55.7", "37.6", "0"))
        assertNull(service(enabled = false).geocode("any"))
        wireMock.verify(0, postRequestedFor(urlEqualTo("/suggest")))
    }

    @Test
    fun `blank token makes zero HTTP calls`() {
        stub(200, suggestion("55.7", "37.6", "0"))
        assertNull(service(token = "  ").geocode("any"))
        wireMock.verify(0, postRequestedFor(urlEqualTo("/suggest")))
    }

    @Test
    fun `daily cap reached makes zero HTTP calls and does not charge`() {
        stub(200, suggestion("55.7", "37.6", "0"))
        val redis = mock<StringRedisTemplate>()
        val ops = mock<ValueOperations<String, String>>()
        whenever(redis.opsForValue()).thenReturn(ops)
        whenever(ops.get(any())).thenReturn("10") // already at cap of 10
        assertNull(service(dailyCap = 10, redis = redis).geocode("any"))
        wireMock.verify(0, postRequestedFor(urlEqualTo("/suggest")))
        verify(ops, never()).increment(any()) // never charged when over budget
    }

    @Test
    fun `budget is charged only AFTER a real response — a 5xx never charges`() {
        stub(500, "boom")
        val redis = mock<StringRedisTemplate>()
        val ops = mock<ValueOperations<String, String>>()
        whenever(redis.opsForValue()).thenReturn(ops)
        whenever(ops.get(any())).thenReturn(null) // under budget
        assertNull(service(dailyCap = 10, redis = redis).geocode("any"))
        // The call hit DaData but failed (5xx) → must NOT burn budget (no lock-out
        // on an outage). chargeBudget is only reached on a 2xx body.
        verify(ops, never()).increment(any())
    }

    @Test
    fun `redis down does not block geocoding`() {
        stub(200, suggestion("55.7", "37.6", "0"))
        val redis = mock<StringRedisTemplate>()
        val ops = mock<ValueOperations<String, String>>()
        whenever(redis.opsForValue()).thenReturn(ops)
        whenever(ops.get(any())).thenReturn(null) // Redis unavailable → not over budget
        val r = service(dailyCap = 10, redis = redis).geocode("any")
        assertEquals(PrecisionLevel.EXACT, r?.precisionLevel)
    }
}

private fun GeocodeResult?.precisionLevelOrNull(): PrecisionLevel? = this?.precisionLevel
