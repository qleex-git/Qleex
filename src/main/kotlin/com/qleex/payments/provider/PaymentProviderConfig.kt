package com.qleex.payments.provider

import com.qleex.payments.PaymentFlowProperties
import com.qleex.payments.enums.PaymentProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import java.net.http.HttpClient
import java.time.Clock
import java.time.Duration

/**
 * W12.E #2: All three T-Bank beans gate on `app.payments.provider=TBANK`,
 * not on `app.payments.tbank.terminal-key`. The terminal-key gate looked
 * cleaner but `@ConditionalOnProperty` matches "property exists with any
 * non-empty value", and the test profile sets `terminal-key=""` to keep
 * Spring config schema-valid — that empty string would still register
 * the beans, then `TBankSigner.init {}` would throw on the empty key
 * inside the constructor and crash test boot. The provider-name gate is
 * an explicit, single-source switch that doesn't depend on credential
 * truthiness, so it's the durable choice. Production sets
 * `app.payments.provider=TBANK` + populates the credentials; tests leave
 * the property unset and fall through to [stubPort] via
 * `@ConditionalOnMissingBean`.
 */
@Configuration
@EnableConfigurationProperties(TBankProperties::class, PaymentFlowProperties::class)
class PaymentProviderConfig {

    @Bean
    @ConditionalOnProperty("app.payments.provider", havingValue = "TBANK")
    fun tbankPort(props: TBankProperties, signer: TBankSigner, customerService: TBankCustomerService, apiMetrics: com.qleex.analytics.telemetry.ExternalApiMetrics, clock: Clock): PaymentProviderPort =
        TBankPaymentProviderPort(props, signer, customerService, apiMetrics, clock)

    @Bean
    @ConditionalOnProperty("app.payments.provider", havingValue = "TBANK")
    fun tbankSigner(props: TBankProperties): TBankSigner =
        TBankSigner(props)

    @Bean
    @ConditionalOnProperty("app.payments.provider", havingValue = "TBANK")
    fun tbankCustomerService(props: TBankProperties, signer: TBankSigner): TBankCustomerService {
        val restClient = RestClient.builder()
            .baseUrl(props.baseUrl)
            .defaultHeaders { h -> h.contentType = MediaType.APPLICATION_JSON }
            .requestFactory(
                JdkClientHttpRequestFactory(
                    HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
                ).also { it.setReadTimeout(Duration.ofSeconds(30)) }
            )
            .build()
        return TBankCustomerService(props, signer, restClient)
    }

    @Bean
    @ConditionalOnMissingBean(PaymentProviderPort::class)
    fun stubPort(): PaymentProviderPort = StubPaymentProviderPort()

    @Bean
    fun legacyProviderResolver(
        activePort: PaymentProviderPort,
        tbankSigner: TBankSigner?,
        tbankCustomerService: TBankCustomerService?,
        tbankProperties: TBankProperties,
        apiMetrics: com.qleex.analytics.telemetry.ExternalApiMetrics,
        clock: Clock,
    ): LegacyProviderResolver {
        val ports = mutableMapOf<PaymentProvider, PaymentProviderPort>()
        ports[PaymentProvider.STUB] = StubPaymentProviderPort()

        when (activePort) {
            is TBankPaymentProviderPort -> ports[PaymentProvider.TBANK] = activePort
            is StubPaymentProviderPort -> {} // already in map
        }

        // Register T-Bank legacy port (if credentials configured but not active)
        if (tbankSigner != null && tbankCustomerService != null &&
            activePort !is TBankPaymentProviderPort) {
            ports.putIfAbsent(PaymentProvider.TBANK, TBankPaymentProviderPort(tbankProperties, tbankSigner, tbankCustomerService, apiMetrics, clock))
        }

        return LegacyProviderResolver(ports)
    }
}
