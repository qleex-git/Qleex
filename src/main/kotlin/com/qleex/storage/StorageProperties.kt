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
    // Comma-separated origins allowed to PUT directly to S3 (browser presigned upload)
    // Local: "*"  |  Prod: "https://qleex.com,https://master.qleex.com,https://admin.qleex.com"
    val corsOrigins: String = "*",
    val uploadRateLimit: Int = 50,
    val uploadRateLimitWindowMinutes: Long = 60,
)
