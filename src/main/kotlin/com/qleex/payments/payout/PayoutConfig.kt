package com.qleex.payments.payout

import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
@EnableConfigurationProperties(PayoutProperties::class)
class PayoutConfig(
    private val properties: PayoutProperties,
) {
    @Bean
    fun payoutProviderPort(): PayoutProviderPort {
        return when (properties.provider.uppercase()) {
            "STUB" -> StubPayoutProvider(properties.stubMode)
            // "TBANK" → TBankPayoutProvider will be added when credentials are available
            else -> StubPayoutProvider(properties.stubMode)
        }
    }
}
