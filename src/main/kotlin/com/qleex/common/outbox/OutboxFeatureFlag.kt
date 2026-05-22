package com.qleex.common.outbox

import org.springframework.stereotype.Component

/**
 * Wave 2c — outbox runtime gates.
 *
 * Mirrors the [com.qleex.payments.PaymentsFeatureFlag] pattern: a thin
 * read-only facade over [OutboxProperties] so call-sites don't reach
 * into the properties bean directly and so the gate has one searchable
 * name.
 */
@Component
class OutboxFeatureFlag(private val props: OutboxProperties) {
    val isPerHandlerProcessingEnabled: Boolean get() = props.perHandlerProcessingEnabled
}
