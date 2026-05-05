package com.qleex.payments

import com.qleex.common.exception.BusinessRuleException
import org.springframework.stereotype.Component

/**
 * Single source of truth for the `app.payments.enabled` runtime gate.
 *
 * Use [require] in controllers / services that mutate money state, and the
 * [OnPaymentsEnabled] meta-annotation on schedulers / beans that should not
 * exist at all when payments are disabled.
 *
 * The boolean property [PaymentFlowProperties.enabled] remains the underlying
 * config; this bean exists so call-sites do not duplicate the throw-message
 * and so the gate has one searchable name.
 */
@Component
class PaymentsFeatureFlag(private val props: PaymentFlowProperties) {
    val isEnabled: Boolean get() = props.enabled

    /**
     * Throw a uniform "payments off" error unless caller passes a domain-specific
     * [reason] (e.g. "Чаевые временно недоступны"). Keeps the BusinessRuleException
     * surface stable for the global exception handler.
     */
    fun require(reason: String = DEFAULT_REASON) {
        if (!props.enabled) throw BusinessRuleException(reason)
    }

    companion object {
        const val DEFAULT_REASON: String = "Платежи временно отключены"
    }
}
