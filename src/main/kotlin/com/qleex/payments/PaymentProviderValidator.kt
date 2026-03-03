package com.qleex.payments

import jakarta.annotation.PostConstruct
import org.springframework.beans.factory.annotation.Value
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

@Component
class PaymentProviderValidator(
    @Value("\${app.payments.provider:STUB}") private val provider: String,
    private val env: Environment,
) {
    @PostConstruct
    fun validate() {
        if ("prod" in env.activeProfiles && provider == "STUB") {
            throw IllegalStateException(
                "STUB payment provider is not allowed in production. Set PAYMENT_PROVIDER=YOOKASSA."
            )
        }
    }
}
