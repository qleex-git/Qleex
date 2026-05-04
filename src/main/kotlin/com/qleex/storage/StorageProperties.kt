package com.qleex.storage

import jakarta.validation.constraints.NotBlank
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

@Validated
@ConfigurationProperties(prefix = "app.storage")
data class StorageProperties(
    @field:NotBlank val endpoint: String,
    @field:NotBlank val region: String,
    @field:NotBlank val accessKey: String,
    @field:NotBlank val secretKey: String,
    @field:NotBlank val bucket: String,
    @field:NotBlank val publicUrl: String,
    val pathStyle: Boolean = true,
    // F91: comma-separated origins allowed to PUT directly to S3 (browser
    // presigned upload). Default empty + @NotBlank — a misconfigured prod
    // deploy without `APP_STORAGE_CORS_ORIGINS` set will fail-fast at
    // startup rather than silently falling back to the previous "*"
    // wildcard, which combined with `allowCredentials` made the bucket
    // accessible from any origin.
    //
    // Local dev:  app.storage.cors-origins=*
    // Prod:       app.storage.cors-origins=https://qleex.com,https://master.qleex.com,https://admin.qleex.com
    @field:NotBlank val corsOrigins: String = "",
    val uploadRateLimit: Int = 50,
    val uploadRateLimitWindowMinutes: Long = 60,
)
