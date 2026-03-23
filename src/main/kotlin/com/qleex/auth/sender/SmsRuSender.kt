package com.qleex.auth.sender

import com.fasterxml.jackson.annotation.JsonProperty
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Duration

@Component
@ConditionalOnProperty("app.auth.senders.sms-ru.enabled", havingValue = "true")
class SmsRuSender(
    private val props: SenderProperties,
    private val meterRegistry: MeterRegistry,
    private val apiMetrics: com.qleex.analytics.telemetry.ExternalApiMetrics,
) : SmsSender {
    private val log = LoggerFactory.getLogger(SmsRuSender::class.java)

    private val restClient: RestClient = RestClient.builder()
        .baseUrl(props.smsRu.baseUrl)
        .requestFactory(
            JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(),
            ).also { it.setReadTimeout(Duration.ofSeconds(5)) }
        )
        .build()

    override fun sendSms(phone: String, message: String) {
        try {
            apiMetrics.record(
                com.qleex.analytics.telemetry.ExternalApiMetrics.Providers.SMS,
                com.qleex.analytics.telemetry.ExternalApiMetrics.Operations.SEND_SMS,
            ) {
                val response = restClient.get()
                    .uri("/sms/send?api_id={apiId}&to={to}&msg={msg}&json=1",
                        props.smsRu.apiId, phone, message)
                    .retrieve()
                    .body(SmsRuResponse::class.java)
                    ?: throw SenderException("sms_ru", null, "Empty response")

                if (response.status != 100) {
                    throw SenderException("sms_ru", response.status.toString(),
                        "SMS.ru error: status=${response.status}")
                }
            }
            meterRegistry.counter("otp.delivery", "provider", "sms_ru", "status", "sent").increment()
        } catch (e: SenderException) {
            meterRegistry.counter("otp.delivery", "provider", "sms_ru", "status", "failed").increment()
            throw e
        } catch (e: Exception) {
            meterRegistry.counter("otp.delivery", "provider", "sms_ru", "status", "failed").increment()
            throw SenderException("sms_ru", null, "SMS.ru request failed: ${e.message}", e)
        }
    }
}

data class SmsRuResponse(
    val status: Int = 0,
    @JsonProperty("status_code") val statusCode: Int? = null,
    val sms: Map<String, Any>? = null,
    val balance: String? = null,
)
