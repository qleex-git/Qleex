package com.qleex.payments.provider

import com.qleex.payments.enums.PaymentProvider
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Resolves the correct PaymentProviderPort for a given payment.
 *
 * New payments → active provider (determined by app.payments.provider).
 * Lifecycle operations (capture, cancel, refund, reconcile) → provider from payment.provider field.
 *
 * This enables dual-provider coexistence during migration:
 * - New payments go through TBANK
 * - Old YOOKASSA payments continue their lifecycle until fully closed
 * - YooKassa cleanup: only when no PENDING/AUTHORIZED/CREATING payments remain
 *   and no unclosed refunds exist, and chargeback window (180 days) has passed
 */
@Component
class LegacyProviderResolver(
    private val providerPorts: Map<PaymentProvider, PaymentProviderPort>,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Get provider port for a specific payment's provider.
     * Used for lifecycle operations (capture, cancel, refund, reconcile, webhook).
     */
    fun resolve(provider: PaymentProvider): PaymentProviderPort {
        return providerPorts[provider]
            ?: run {
                log.warn("No provider port configured for {}, falling back to STUB", provider)
                providerPorts[PaymentProvider.STUB]
                    ?: throw IllegalStateException("No STUB provider port available")
            }
    }
}
