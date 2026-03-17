package com.qleex.payments.payout

import jakarta.annotation.PostConstruct
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment

@Configuration
@EnableConfigurationProperties(PayoutProperties::class)
class PayoutConfig(
    private val properties: PayoutProperties,
    private val encryptionService: PayoutEncryptionService,
    private val env: Environment,
) {
    @PostConstruct
    fun validateEncryption() {
        if (properties.enabled && "prod" in env.activeProfiles && !encryptionService.isConfigured) {
            throw IllegalStateException(
                "PAYOUT_ENCRYPTION_KEY is required when payouts are enabled in production"
            )
        }
    }

    @Bean
    fun payoutProviderPort(): PayoutProviderPort {
        return when (properties.provider.uppercase()) {
            "STUB" -> StubPayoutProvider(properties.stubMode)
            // "TBANK" → TBankPayoutProvider will be added when credentials are available
            else -> StubPayoutProvider(properties.stubMode)
        }
    }
}
