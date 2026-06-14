package com.qleex.storage

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.CORSConfiguration
import software.amazon.awssdk.services.s3.model.CORSRule
import software.amazon.awssdk.services.s3.model.PutBucketCorsRequest
import software.amazon.awssdk.services.s3.model.S3Exception

/**
 * Configures S3 bucket CORS on startup so browsers can PUT files directly
 * via presigned URLs from different origins (e.g. localhost:3000 → localhost:9000).
 *
 * Works for both MinIO (local) and Yandex Object Storage (prod) since both
 * implement the S3 PutBucketCors API.
 *
 * Origins controlled via: S3_CORS_ORIGINS env var
 *   Local:  "*"  (default)
 *   Prod:   "https://qleex.com,https://master.qleex.com,https://admin.qleex.com"
 */
@Component
class StorageInitializer(
    private val s3Client: S3Client,
    private val properties: StorageProperties,
    private val environment: Environment,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @PostConstruct
    fun configureBucketCors() {
        val origins = properties.corsOrigins
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val isLocalProfile = environment.activeProfiles.any { it in setOf("local", "test", "e2e") }
        if ("*" in origins && !isLocalProfile) {
            throw IllegalStateException(
                "S3_CORS_ORIGINS is wildcard '*' on non-local profile. " +
                    "Set explicit origins: S3_CORS_ORIGINS=https://qleex.com,https://master.qleex.com"
            )
        }

        try {
            val corsRule = CORSRule.builder()
                .allowedHeaders("*")
                .allowedMethods("GET", "PUT", "HEAD")
                .allowedOrigins(origins)
                .exposeHeaders("ETag")
                .maxAgeSeconds(3600)
                .build()

            s3Client.putBucketCors(
                PutBucketCorsRequest.builder()
                    .bucket(properties.bucket)
                    .corsConfiguration(CORSConfiguration.builder().corsRules(corsRule).build())
                    .build()
            )
            log.info("S3 bucket CORS configured: bucket={}, origins={}", properties.bucket, origins)
        } catch (e: S3Exception) {
            // 403 = the bucket SA lacks PutBucketCors (least-privilege). This is EXPECTED in prod:
            // CORS is owned by Terraform (infra/terraform/modules/s3) and already applied correctly,
            // so this is informational, not a warning. Any other status is unexpected → WARN.
            if (e.statusCode() == 403) {
                log.info(
                    "S3 bucket CORS not set by app (403) — managed by Terraform (IaC). bucket={}",
                    properties.bucket,
                )
            } else {
                log.warn("Could not configure S3 bucket CORS (status={}): {}", e.statusCode(), e.awsErrorDetails()?.errorMessage())
            }
        } catch (e: Exception) {
            log.warn("Could not configure S3 bucket CORS: {}", e.message)
        }
    }
}
