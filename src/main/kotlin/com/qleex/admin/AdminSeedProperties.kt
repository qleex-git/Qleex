package com.qleex.admin

import jakarta.annotation.PostConstruct
import jakarta.validation.constraints.NotNull
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.admin.seed")
data class AdminSeedProperties(
    @field:NotNull
    val enabled: Boolean = false,
    val phone: String? = null,
    val email: String? = null,
) {
    @PostConstruct
    fun validate() {
        if (!enabled) return
        val hasPhone = !phone.isNullOrBlank()
        val hasEmail = !email.isNullOrBlank()
        require(hasPhone || hasEmail) {
            "app.admin.seed.enabled=true requires at least one non-blank value: " +
                "app.admin.seed.phone or app.admin.seed.email"
        }
    }

    /** Normalized: blank/whitespace → null at binding time */
    val effectivePhone: String? get() = phone?.trim()?.takeIf { it.isNotBlank() }
    val effectiveEmail: String? get() = email?.trim()?.takeIf { it.isNotBlank() }
}
