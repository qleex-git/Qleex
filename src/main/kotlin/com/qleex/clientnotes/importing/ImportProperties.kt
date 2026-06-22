package com.qleex.clientnotes.importing

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * T1.2 — client-import family flag (manual past-visit entry + file import). Default OFF; the manual
 * past-visit endpoint and (future) file-import flow check it. Auto-registered via
 * `@ConfigurationPropertiesScan`. Mirrored on the frontend by `NEXT_PUBLIC_CLIENT_IMPORT_ENABLED`.
 */
@Validated
@ConfigurationProperties(prefix = "app.clients.import")
data class ImportProperties(
    val enabled: Boolean = false,
)
