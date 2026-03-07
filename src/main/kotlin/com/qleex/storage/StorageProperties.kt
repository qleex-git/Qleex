package com.qleex.storage

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties(prefix = "app.storage")
data class StorageProperties(
    val endpoint: String,
    val region: String,
    val accessKey: String,
    val secretKey: String,
    val bucket: String,
    val publicUrl: String,
    val pathStyle: Boolean = true,
    // Comma-separated origins allowed to PUT directly to S3 (browser presigned upload)
    // Local: "*"  |  Prod: "https://qleex.com,https://master.qleex.com,https://admin.qleex.com"
    val corsOrigins: String = "*",
    val uploadRateLimit: Int = 50,
    val uploadRateLimitWindowMinutes: Long = 60,
)
