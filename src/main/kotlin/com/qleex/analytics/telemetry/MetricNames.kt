package com.qleex.analytics.telemetry

object MetricNames {
    const val EXTERNAL_API_DURATION = "qleex.external_api.duration"
    const val EXTERNAL_API_ERRORS = "qleex.external_api.errors"
    const val ANALYTICS_EVENT_INGESTED = "qleex.analytics.event.ingested"
    const val ANALYTICS_EVENT_UNKNOWN = "qleex.analytics.event.unknown"
    const val ANALYTICS_EVENT_MISSING_PROP = "qleex.analytics.event.missing_prop"

    const val CONSENT_EVENTS_DROPPED = "consent.events.dropped"
    const val CONSENT_EVENTS_REDUCED = "consent.events.reduced"
    const val CONSENT_EVENTS_FULL = "consent.events.full"
    const val CONSENT_DEVICE_ID_MISSING = "consent.device_id.missing"
}
