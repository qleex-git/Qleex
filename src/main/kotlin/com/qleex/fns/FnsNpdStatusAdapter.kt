package com.qleex.fns

import com.qleex.masters.enums.TaxStatus
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Service
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.HttpServerErrorException
import org.springframework.web.client.ResourceAccessException
import org.springframework.web.client.RestClient
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Public ФНС НПД status endpoint adapter.
 *
 * Endpoint: `POST https://statusnpd.nalog.ru/api/v1/tracker/taxpayer_status`
 *
 * - Free, no authentication
 * - **Rate limit: 2 req/min per IP** — caller must throttle (Redis token
 *   bucket recommended for production scale)
 * - Response shape: `{status: bool, message: str}`. Note: there is also an
 *   older `{success, found}` shape — we accept both via JSON parser
 * - Returns NO ФИО, NO registration date — for that we need DaData fallback
 *
 * Source spec: npd.nalog.ru/html/sites/www.npd.nalog.ru/api_statusnpd_nalog_ru.pdf
 */
@Service
class FnsNpdStatusAdapter(
    private val properties: FnsNpdProperties,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) : InnVerificationPort {

    private val log = LoggerFactory.getLogger(FnsNpdStatusAdapter::class.java)

    private val restClient: RestClient = RestClient.builder()
        .requestFactory(buildRequestFactory(properties.statusTimeoutMs))
        .baseUrl(properties.statusEndpoint)
        .defaultHeader(HttpHeaders.USER_AGENT, "Qleex/1.5 (+https://qleex.com)")
        .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
        .build()

    override fun verify(inn: String, taxStatus: TaxStatus, requestDate: LocalDate): InnVerificationResult {
        val now = Instant.now(clock)

        // Endpoint only knows about НПД status. For ИП/ООО the answer is always
        // "not НПД" — caller should route to DaData, not us.
        if (taxStatus != TaxStatus.NPD) {
            return InnVerificationResult.PermanentFailure(
                checkedAt = now,
                reason = "FNS_NPD_NOT_APPLICABLE_FOR_NON_NPD",
            )
        }

        val payload = objectMapper.createObjectNode().apply {
            put("inn", inn)
            put("requestDate", requestDate.format(DateTimeFormatter.ISO_LOCAL_DATE))
        }
        val payloadJson: String = objectMapper.writeValueAsString(payload)

        return try {
            val response = restClient.post()
                .uri(properties.statusEndpoint)
                .contentType(MediaType.APPLICATION_JSON)
                .body(payloadJson)
                .retrieve()
                .body(String::class.java)
                ?: return InnVerificationResult.TransientFailure(now, "FNS_NPD_EMPTY_BODY")

            val parsed = objectMapper.readTree(response) as? ObjectNode
                ?: return InnVerificationResult.TransientFailure(now, "FNS_NPD_NON_OBJECT")

            // New shape: {status: true|false, message: str}
            val statusFlag: Boolean? = when {
                parsed.has("status") && parsed.get("status").isBoolean -> parsed.get("status").asBoolean()
                parsed.has("success") && parsed.has("found") -> {
                    val success = parsed.get("success").asInt(0) == 1
                    val found = parsed.get("found").asInt(0) == 1
                    if (success) found else null
                }
                else -> null
            }
            val message = parsed.get("message")?.asText() ?: ""

            when (statusFlag) {
                true -> InnVerificationResult.Verified(
                    checkedAt = now,
                    provider = "FNS_NPD",
                )
                false -> InnVerificationResult.StatusMismatch(
                    checkedAt = now,
                    message = message.ifBlank { "ИНН не зарегистрирован как плательщик НПД" },
                )
                null -> InnVerificationResult.TransientFailure(
                    checkedAt = now,
                    reason = "FNS_NPD_UNRECOGNISED_RESPONSE",
                )
            }
        } catch (e: HttpClientErrorException) {
            // 4xx — likely invalid ИНН format the server rejected. Don't retry.
            log.warn("FNS НПД status check 4xx for ИНН {}: {}", maskInn(inn), e.statusCode)
            InnVerificationResult.PermanentFailure(now, "FNS_NPD_HTTP_${e.statusCode.value()}")
        } catch (e: HttpServerErrorException) {
            // 5xx — schedule retry
            log.warn("FNS НПД status check 5xx for ИНН {}: {}", maskInn(inn), e.statusCode)
            InnVerificationResult.TransientFailure(now, "FNS_NPD_HTTP_${e.statusCode.value()}")
        } catch (e: ResourceAccessException) {
            log.warn("FNS НПД status check timeout/network for ИНН {}: {}", maskInn(inn), e.message)
            InnVerificationResult.TransientFailure(now, "FNS_NPD_TIMEOUT")
        } catch (e: Exception) {
            log.warn("FNS НПД status check unexpected error for ИНН {}", maskInn(inn), e)
            InnVerificationResult.TransientFailure(now, "FNS_NPD_UNEXPECTED:${e.javaClass.simpleName}")
        }
    }

    private fun buildRequestFactory(timeoutMs: Long): SimpleClientHttpRequestFactory =
        SimpleClientHttpRequestFactory().apply {
            setConnectTimeout(timeoutMs.toInt())
            setReadTimeout(timeoutMs.toInt())
        }

    private fun maskInn(inn: String): String =
        if (inn.length >= 6) inn.take(4) + "*".repeat(inn.length - 6) + inn.takeLast(2)
        else "*".repeat(inn.length)
}
