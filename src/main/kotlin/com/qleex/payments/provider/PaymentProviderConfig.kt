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
import java.time.Duration

@Configuration
@EnableConfigurationProperties(TBankProperties::class, PaymentFlowProperties::class)
class PaymentProviderConfig {

    @Bean
    @ConditionalOnProperty("app.payments.provider", havingValue = "TBANK")
    fun tbankPort(props: TBankProperties, signer: TBankSigner, customerService: TBankCustomerService, apiMetrics: com.qleex.analytics.telemetry.ExternalApiMetrics): PaymentProviderPort =
        TBankPaymentProviderPort(props, signer, customerService, apiMetrics)

    // TODO: revert to @ConditionalOnProperty("app.payments.tbank.terminal-key") before prod
    //  Workaround: empty terminal-key matches "property exists" → TBankSigner.init{} throws in test profile
    @Bean
    @ConditionalOnProperty("app.payments.provider", havingValue = "TBANK")
    fun tbankSigner(props: TBankProperties): TBankSigner =
        TBankSigner(props)

    // TODO: revert to @ConditionalOnProperty("app.payments.tbank.terminal-key") before prod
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
            ports.putIfAbsent(PaymentProvider.TBANK, TBankPaymentProviderPort(tbankProperties, tbankSigner, tbankCustomerService, apiMetrics))
        }

        return LegacyProviderResolver(ports)
    }
}
