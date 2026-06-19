package com.qleex.location

import com.qleex.masters.enums.PrecisionLevel
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Service
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.HttpServerErrorException
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Geocodes a free-text address to coordinates via DaData's free-tier
 * **suggest/address** API. Best-effort enrichment: every failure path
 * (disabled, no token, budget exhausted, 4xx, 5xx, timeout, malformed, no
 * usable geo) returns null — it MUST never break a profile save.
 *
 * Quota isolation: a Redis daily counter (`dadata:geocode:<MSK-date>`) enforces
 * [AddressGeocodingProperties.dailyCap] so backend calls can't starve the
 * frontend's separate 10k/day pool. The counter is checked before each HTTP
 * call; when over cap the call is skipped (returns null).
 *
 * HTTP shape (RestClient + error ladder) mirrors `fns/FnsNpdStatusAdapter`.
 */
@Service
class AddressGeocodingService(
    private val props: AddressGeocodingProperties,
    private val objectMapper: ObjectMapper,
    private val redisTemplate: StringRedisTemplate,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(AddressGeocodingService::class.java)

    private val restClient: RestClient = run {
        val builder = RestClient.builder()
            .requestFactory(SimpleClientHttpRequestFactory().apply {
                setConnectTimeout(Duration.ofMillis(props.timeoutMs))
                setReadTimeout(Duration.ofMillis(props.timeoutMs))
            })
            .baseUrl(props.suggestEndpoint)
            .defaultHeader(HttpHeaders.USER_AGENT, "Qleex/1.x (+https://qleex.com)")
            .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
        props.token?.let { builder.defaultHeader(HttpHeaders.AUTHORIZATION, "Token $it") }
        builder.build()
    }

    /**
     * @return geocode result, or null when not configured / over daily budget /
     *         DaData unreachable / address not resolvable to coordinates.
     */
    fun geocode(rawAddress: String): GeocodeResult? {
        if (!props.isConfigured()) return null
        val query = rawAddress.trim()
        if (query.isBlank()) return null
        if (props.dailyCap > 0 && !tryConsumeBudget()) {
            meterRegistry.counter("geocode_total", "result", "cap").increment()
            log.warn("DaData geocode skipped — daily cap {} reached", props.dailyCap)
            return null
        }

        val payload = objectMapper.createObjectNode().apply {
            put("query", query)
            put("count", 1)
        }

        return try {
            val body = restClient.post()
                .contentType(MediaType.APPLICATION_JSON)
                .body(objectMapper.writeValueAsString(payload))
                .retrieve()
                .body(String::class.java)
                ?: return miss("empty_body")

            val first = objectMapper.readTree(body)
                ?.get("suggestions")?.takeIf { it.isArray && !it.isEmpty }
                ?.get(0)?.get("data")
                ?: return miss("no_suggestion")

            mapData(first)
        } catch (e: HttpClientErrorException) {
            // 403 = bad token OR exhausted balance; 4xx = bad input. Don't retry.
            log.warn("DaData geocode 4xx: {}", e.statusCode)
            meterRegistry.counter("geocode_total", "result", "error").increment()
            null
        } catch (e: HttpServerErrorException) {
            log.warn("DaData geocode 5xx: {}", e.statusCode)
            meterRegistry.counter("geocode_total", "result", "error").increment()
            null
        } catch (e: ResourceAccessException) {
            log.warn("DaData geocode timeout/network: {}", e.message)
            meterRegistry.counter("geocode_total", "result", "error").increment()
            null
        } catch (e: Exception) {
            log.warn("DaData geocode unexpected error: {}", e.javaClass.simpleName)
            meterRegistry.counter("geocode_total", "result", "error").increment()
            null
        }
    }

    private fun mapData(data: JsonNode): GeocodeResult? {
        val lat = data.get("geo_lat")?.asText()?.toDoubleOrNull()
        val lon = data.get("geo_lon")?.asText()?.toDoubleOrNull()
        // qc_geo: 0 exact house, 1 nearest house, 2 street, 3 settlement, 4 city,
        // 5 (or absent) = coordinates not determined.
        val qc = data.get("qc_geo")?.asText()?.toIntOrNull()
        if (lat == null || lon == null || qc == null || qc == 5) return miss("no_geo")
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return miss("invalid_coords")

        val precision = when (qc) {
            0, 1 -> PrecisionLevel.EXACT
            2 -> PrecisionLevel.GENERALIZED
            3, 4 -> PrecisionLevel.AREA
            else -> return miss("no_geo")
        }
        val confidence = when (qc) {
            0 -> 1.0; 1 -> 0.9; 2 -> 0.7; 3 -> 0.4; else -> 0.2
        }
        meterRegistry.counter("geocode_total", "result", "ok", "precision", precision.name).increment()
        return GeocodeResult(
            latitude = lat,
            longitude = lon,
            precisionLevel = precision,
            fiasId = data.get("fias_id")?.asText()?.takeIf { it.isNotBlank() },
            kladrId = data.get("kladr_id")?.asText()?.takeIf { it.isNotBlank() },
            confidence = confidence,
        )
    }

    private fun miss(reason: String): GeocodeResult? {
        meterRegistry.counter("geocode_total", "result", "no_result", "reason", reason).increment()
        return null
    }

    /** INCR a per-MSK-day counter; false when over the daily cap. */
    private fun tryConsumeBudget(): Boolean {
        val key = "dadata:geocode:${mskDate()}"
        val ops = redisTemplate.opsForValue()
        // Seed the key WITH a TTL atomically (SET key 0 NX EX 26h) before INCR, so
        // the counter can never leak un-expired — a separate INCR-then-EXPIRE pair
        // would lose its TTL forever if the EXPIRE failed after the INCR created it.
        ops.setIfAbsent(key, "0", Duration.ofHours(26))
        val count = ops.increment(key) ?: return true // Redis down → don't block saves
        return count <= props.dailyCap
    }

    private fun mskDate(): String =
        ZonedDateTime.now(clock).withZoneSameInstant(MSK).toLocalDate().toString()

    private companion object {
        val MSK: ZoneId = ZoneId.of("Europe/Moscow")
    }
}
