package com.qleex.masters

import org.springframework.stereotype.Component

/**
 * Single searchable name for the `app.feature-flags.masters-availability.enabled`
 * runtime gate (the slot-accurate date/time catalog filter).
 *
 * Mirrors [com.qleex.payments.PaymentsFeatureFlag]. Call [isEnabled] in the
 * catalog service to choose between the availability-aware path and the legacy
 * (schedule-level) path. There is intentionally no `require()` throw variant —
 * a disabled flag must *silently* fall back to the existing catalog behavior,
 * never error, since this is the public discovery endpoint.
 */
@Component
class MasterAvailabilityFeatureFlag(private val props: MasterAvailabilityProperties) {
    val isEnabled: Boolean get() = props.enabled
    val candidateCap: Int get() = props.candidateCap
    val stageTwoTimeoutMs: Long get() = props.stageTwoTimeoutMs
    val slotPreviewCount: Int get() = props.slotPreviewCount
}
