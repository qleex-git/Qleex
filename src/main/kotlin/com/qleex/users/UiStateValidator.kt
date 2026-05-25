package com.qleex.users

import com.qleex.common.exception.BusinessRuleException
import org.springframework.stereotype.Component
import java.time.Instant

/**
 * Server-side allowlist + per-key type validation for the PATCH /me/ui-state
 * endpoint. The endpoint accepts `Map<String, Any?>` from the client; without
 * this gate, an authenticated client could write arbitrary keys / values /
 * sizes into the users.ui_state JSONB column → unbounded row growth, storage
 * abuse, and potential XSS surface if values are later rendered.
 *
 * To add a new UI-state key: add an enum entry with its validator, then
 * surface it on the FE Zod schema. Keys are stored in JSON as camelCase
 * (derived from the enum name).
 */
@Component
class UiStateValidator {

    /**
     * Allowlist of every legal ui_state key. Values must pass the per-key
     * validator. Adding a new key here is a deliberate, reviewable change.
     */
    enum class UiStateKey(val validator: (Any?) -> Boolean) {
        EMAIL_BANNER_DISMISSED_AT(::isIsoTimestampOrNull),
        PUSH_PROMPT_DISMISSED_AT(::isIsoTimestampOrNull),
        GEOLOCATION_DISMISSED_AT(::isIsoTimestampOrNull),
        PREFERRED_ROUTE_MODE({ v -> v == null || (v is String && v in ROUTE_MODES) }),
        PREFERRED_MAP_PROVIDER({ v -> v == null || (v is String && v in MAP_PROVIDERS) }),
        SHOULD_OFFER_PUSH({ v -> v == null || v is Boolean }),
        ;

        /** SCREAMING_SNAKE → camelCase. EMAIL_BANNER_DISMISSED_AT → emailBannerDismissedAt. */
        val jsonKey: String = name.lowercase()
            .split('_')
            .mapIndexed { i, part ->
                if (i == 0) part else part.replaceFirstChar(Char::titlecase)
            }
            .joinToString("")

        companion object {
            private val byJsonKey: Map<String, UiStateKey> = entries.associateBy { it.jsonKey }
            fun forJsonKey(key: String): UiStateKey? = byJsonKey[key]
        }
    }

    /**
     * Validate the [patch]; return the validated payload (same map, narrowed
     * by allowlist). Throws [BusinessRuleException] on any violation —
     * GlobalExceptionHandler turns that into HTTP 400.
     */
    fun validate(patch: Map<String, Any?>): Map<String, Any?> {
        if (patch.size > MAX_KEYS) {
            throw BusinessRuleException("ui_state patch too many keys (max $MAX_KEYS)")
        }
        val validated = LinkedHashMap<String, Any?>(patch.size)
        for ((key, value) in patch) {
            val allowed = UiStateKey.forJsonKey(key)
                ?: throw BusinessRuleException("ui_state: unknown key '$key'")
            // Length check BEFORE validator so a giant string can't tank a
            // slow validator (e.g. Instant.parse on a 1 MB input). This is
            // defense-in-depth — most validators are also enum-bounded.
            if (value is String && value.length > MAX_VALUE_LENGTH) {
                throw BusinessRuleException("ui_state: value for '$key' too long (max $MAX_VALUE_LENGTH chars)")
            }
            if (!allowed.validator(value)) {
                throw BusinessRuleException("ui_state: invalid value for '$key'")
            }
            validated[key] = value
        }
        return validated
    }

    companion object {
        const val MAX_KEYS = 16
        const val MAX_VALUE_LENGTH = 256

        // Mirror src/components/location/RouteChoiceSheet.tsx
        // type TransportMode = 'car' | 'public' | 'walk' | 'taxi'
        private val ROUTE_MODES = setOf("car", "public", "walk", "taxi")

        // Mirror src/lib/location/analytics.ts
        // type RouteProvider = 'yandex_maps' | 'yandex_go' | 'two_gis' |
        //                      'google_maps' | 'apple_maps' | 'system_fallback'
        private val MAP_PROVIDERS = setOf(
            "yandex_maps", "yandex_go", "two_gis",
            "google_maps", "apple_maps", "system_fallback",
        )

        private fun isIsoTimestampOrNull(v: Any?): Boolean =
            v == null || (v is String && runCatching { Instant.parse(v) }.isSuccess)
    }
}
