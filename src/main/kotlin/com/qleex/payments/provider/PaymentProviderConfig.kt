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
@EnableConfigurationProperties(YooKassaProperties::class, TBankProperties::class, PaymentFlowProperties::class)
class PaymentProviderConfig {

    @Bean
    @ConditionalOnProperty("app.payments.provider", havingValue = "YOOKASSA")
    fun yookassaPort(props: YooKassaProperties): PaymentProviderPort =
        YooKassaPaymentProviderPort(props)

    @Bean
    @ConditionalOnProperty("app.payments.provider", havingValue = "TBANK")
    fun tbankPort(props: TBankProperties, signer: TBankSigner, customerService: TBankCustomerService): PaymentProviderPort =
        TBankPaymentProviderPort(props, signer, customerService)

    @Bean
    @ConditionalOnProperty("app.payments.tbank.terminal-key")
    fun tbankSigner(props: TBankProperties): TBankSigner =
        TBankSigner(props)

    @Bean
    @ConditionalOnProperty("app.payments.tbank.terminal-key")
    fun tbankCustomerService(props: TBankProperties, signer: TBankSigner): TBankCustomerService {
        val restClient = RestClient.builder()
            .baseUrl("https://securepay.tinkoff.ru")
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
        yooKassaProperties: YooKassaProperties,
        tbankProperties: TBankProperties,
    ): LegacyProviderResolver {
        val ports = mutableMapOf<PaymentProvider, PaymentProviderPort>()
        ports[PaymentProvider.STUB] = StubPaymentProviderPort()

        when (activePort) {
            is TBankPaymentProviderPort -> ports[PaymentProvider.TBANK] = activePort
            is YooKassaPaymentProviderPort -> ports[PaymentProvider.YOOKASSA] = activePort
            is StubPaymentProviderPort -> {} // already in map
        }

        // Register YooKassa legacy port for old payment lifecycle (if credentials configured)
        if (yooKassaProperties.shopId.isNotBlank() && yooKassaProperties.secretKey.isNotBlank()) {
            ports.putIfAbsent(PaymentProvider.YOOKASSA, YooKassaPaymentProviderPort(yooKassaProperties))
        }

        // Register T-Bank legacy port (if credentials configured but not active)
        if (tbankSigner != null && tbankCustomerService != null
            && activePort !is TBankPaymentProviderPort) {
            ports.putIfAbsent(PaymentProvider.TBANK, TBankPaymentProviderPort(tbankProperties, tbankSigner, tbankCustomerService))
        }

        return LegacyProviderResolver(ports)
    }
}
