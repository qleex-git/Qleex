package com.qleex.calendarsync

import jakarta.validation.constraints.Positive
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * T2.2 — calendar-sync configuration. `enabled` is the master kill-switch (default OFF → the whole
 * feature is dark: controllers gate on it, the pull scheduler early-returns, and
 * [CalendarSyncEncryptionService] refuses to start in prod without a key only when this is ON).
 *
 * Auto-registered via @ConfigurationPropertiesScan on Application.kt.
 */
@Validated
@ConfigurationProperties(prefix = "app.calendarsync")
data class CalendarSyncProperties(
    val enabled: Boolean = false,
    /** How many days ahead a PULL imports external busy blocks. */
    @field:Positive val pullWindowDays: Int = 60,
    /** Base64 AES key for credential encryption (read directly by CalendarSyncEncryptionService too). */
    val encryptionKey: String = "",
)
