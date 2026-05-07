package com.qleex.analytics.dto

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import kotlin.reflect.KClass

// Bean Validation caps defend the unauthenticated /api/v1/public/events endpoint from
// payload-bombing: 50 events × N kilobytes per field would otherwise reach the JSON parser
// before any service-level guard.
data class TrackEventDto(
    @field:NotBlank
    @field:Size(max = 128)
    val eventName: String,
    @field:Size(max = 128)
    val sessionId: String? = null,
    // F90: @Size validates the entry COUNT only — without [@ValidEventProperties]
    // we'd accept e.g. 50 entries × 100KB string values, ~5MB in. The custom
    // validator caps both key length (≤ MAX_PROPERTY_KEY_LEN) and string-value
    // length (≤ MAX_PROPERTY_VALUE_LEN). Service-level truncation in
    // AnalyticsEventService is still in place as defense-in-depth, but the
    // @Valid layer should reject the request before parsing anything else.
    @field:Size(max = TrackEventConstraints.MAX_PROPERTY_ENTRIES)
    @field:ValidEventProperties
    val properties: Map<String, Any?>? = null,
    @field:Size(max = 2048)
    val pageUrl: String? = null,
    @field:Size(max = 2048)
    val referrer: String? = null,
    @field:Size(max = 32)
    val deviceType: String? = null,
    @field:Size(max = 32)
    val platform: String? = null,
    val timestamp: Long? = null,
    val eventVersion: Int? = null,
)

data class TrackEventsDto(
    @field:Valid
    @field:Size(min = 1, max = 50)
    val events: List<TrackEventDto>,
)

object TrackEventConstraints {
    const val MAX_PROPERTY_ENTRIES = 50
    const val MAX_PROPERTY_KEY_LEN = 64
    const val MAX_PROPERTY_VALUE_LEN = 512
}

@Target(AnnotationTarget.FIELD, AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [EventPropertiesValidator::class])
annotation class ValidEventProperties(
    val message: String =
        "properties: each key ≤ ${TrackEventConstraints.MAX_PROPERTY_KEY_LEN} chars, " +
            "each string value ≤ ${TrackEventConstraints.MAX_PROPERTY_VALUE_LEN} chars",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class EventPropertiesValidator : ConstraintValidator<ValidEventProperties, Map<String, Any?>?> {
    override fun isValid(value: Map<String, Any?>?, context: ConstraintValidatorContext?): Boolean {
        if (value == null) return true
        for ((k, v) in value) {
            if (k.length > TrackEventConstraints.MAX_PROPERTY_KEY_LEN) return false
            // Only string values are length-bounded; numbers / booleans / null
            // pass through. JSON arrays/objects are rejected later by
            // AnalyticsEventService (Map<String, Any?> deserializes them as
            // List/Map and the service only persists primitives).
            if (v is String && v.length > TrackEventConstraints.MAX_PROPERTY_VALUE_LEN) return false
        }
        return true
    }
}
