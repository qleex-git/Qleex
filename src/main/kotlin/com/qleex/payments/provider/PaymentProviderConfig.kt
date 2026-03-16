package com.qleex.payments.provider

import com.qleex.payments.PaymentFlowProperties
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
@EnableConfigurationProperties(YooKassaProperties::class, PaymentFlowProperties::class)
class PaymentProviderConfig {

    @Bean
    @ConditionalOnProperty("app.payments.provider", havingValue = "YOOKASSA")
    fun yookassaPort(props: YooKassaProperties): PaymentProviderPort =
        YooKassaPaymentProviderPort(props)

    @Bean
    @ConditionalOnMissingBean(PaymentProviderPort::class)
    fun stubPort(): PaymentProviderPort = StubPaymentProviderPort()
}
