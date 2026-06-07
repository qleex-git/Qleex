package com.qleex.payments

import jakarta.annotation.PostConstruct
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

@Component
class PaymentProviderValidator(
    @Value("\${app.payments.provider:STUB}") private val provider: String,
    @Value("\${app.payments.enabled:false}") private val paymentsEnabled: Boolean,
    private val env: Environment,
) {
    @PostConstruct
    fun validate() {
        // STUB is only a problem when payments are actually switched on in prod.
        // With app.payments.enabled=false (Offline Settlement Mode launch posture)
        // no payment is ever taken, so STUB is the correct, harmless default and
        // the TBANK provider beans aren't wired. Mirrors PayoutConfig, which also
        // gates its prod hard-fail on its own feature flag being enabled.
        if (paymentsEnabled && "prod" in env.activeProfiles && provider == "STUB") {
            throw IllegalStateException(
                "STUB payment provider is not allowed in production when payments are enabled. " +
                    "Set PAYMENT_PROVIDER=TBANK, or keep payments disabled (app.payments.enabled=false)."
            )
        }
    }
}
