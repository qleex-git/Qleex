package com.qleex.users

import com.qleex.common.exception.BusinessRuleException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * Unit-level tests for the allowlist + per-key validators. The controller-level
 * tests in [WhoamiControllerTest] cover the HTTP wiring + audit; these cover
 * the validation surface in isolation so a regression here doesn't require
 * spinning the MockMvc context.
 */
class UiStateValidatorTest {

    private val validator = UiStateValidator()

    @Test
    fun `accepts empty patch`() {
        assertThat(validator.validate(emptyMap())).isEmpty()
    }

    @Test
    fun `accepts all known keys with valid values`() {
        val patch = mapOf(
            "emailBannerDismissedAt" to "2026-05-25T14:00:00Z",
            "pushPromptDismissedAt" to "2026-05-25T14:00:00Z",
            "geolocationDismissedAt" to "2026-05-25T14:00:00Z",
            "preferredRouteMode" to "walk",
            "preferredMapProvider" to "yandex_maps",
            "shouldOfferPush" to true,
        )
        val out = validator.validate(patch)
        assertThat(out).isEqualTo(patch)
    }

    @Test
    fun `accepts null value for nullable keys`() {
        val patch = mapOf(
            "emailBannerDismissedAt" to null,
            "preferredRouteMode" to null,
        )
        assertThat(validator.validate(patch)).isEqualTo(patch)
    }

    @Test
    fun `rejects unknown key`() {
        assertThatThrownBy { validator.validate(mapOf("evilKey" to "x")) }
            .isInstanceOf(BusinessRuleException::class.java)
            .hasMessageContaining("unknown key")
    }

    @Test
    fun `rejects bad enum value for preferredRouteMode`() {
        assertThatThrownBy { validator.validate(mapOf("preferredRouteMode" to "JETPACK")) }
            .isInstanceOf(BusinessRuleException::class.java)
            .hasMessageContaining("invalid value")
    }

    @Test
    fun `rejects bad enum value for preferredMapProvider`() {
        assertThatThrownBy { validator.validate(mapOf("preferredMapProvider" to "apple")) }
            .isInstanceOf(BusinessRuleException::class.java)
            .hasMessageContaining("invalid value")
    }

    @Test
    fun `rejects non-ISO timestamp`() {
        assertThatThrownBy { validator.validate(mapOf("emailBannerDismissedAt" to "yesterday")) }
            .isInstanceOf(BusinessRuleException::class.java)
            .hasMessageContaining("invalid value")
    }

    @Test
    fun `rejects wrong type for shouldOfferPush`() {
        assertThatThrownBy { validator.validate(mapOf("shouldOfferPush" to "yes")) }
            .isInstanceOf(BusinessRuleException::class.java)
            .hasMessageContaining("invalid value")
    }

    @Test
    fun `rejects oversized string value`() {
        val big = "x".repeat(UiStateValidator.MAX_VALUE_LENGTH + 1)
        assertThatThrownBy { validator.validate(mapOf("preferredMapProvider" to big)) }
            .isInstanceOf(BusinessRuleException::class.java)
            .hasMessageContaining("too long")
    }

    @Test
    fun `rejects too many keys`() {
        val patch = (1..(UiStateValidator.MAX_KEYS + 1)).associate { "k$it" to "v" }
        assertThatThrownBy { validator.validate(patch) }
            .isInstanceOf(BusinessRuleException::class.java)
            .hasMessageContaining("too many keys")
    }

    @Test
    fun `jsonKey converts SCREAMING_SNAKE to camelCase`() {
        assertThat(UiStateValidator.UiStateKey.EMAIL_BANNER_DISMISSED_AT.jsonKey)
            .isEqualTo("emailBannerDismissedAt")
        assertThat(UiStateValidator.UiStateKey.SHOULD_OFFER_PUSH.jsonKey)
            .isEqualTo("shouldOfferPush")
        assertThat(UiStateValidator.UiStateKey.PREFERRED_MAP_PROVIDER.jsonKey)
            .isEqualTo("preferredMapProvider")
    }
}
