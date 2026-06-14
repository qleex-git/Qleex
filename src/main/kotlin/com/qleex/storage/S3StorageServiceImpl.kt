package com.qleex.storage

import io.github.resilience4j.bulkhead.annotation.Bulkhead
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker
import org.springframework.stereotype.Service
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import software.amazon.awssdk.services.s3.model.S3Exception
import software.amazon.awssdk.services.s3.model.ServerSideEncryption
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest
import java.time.Duration

@Service
class S3StorageServiceImpl(
    private val s3Client: S3Client,
    private val s3Presigner: S3Presigner,
    private val properties: StorageProperties,
) : StorageService {

    override fun generatePresignedUploadUrl(key: String, contentType: String, fileSizeBytes: Long): String {
        // Do NOT sign content-length: the browser sets Content-Length automatically and any mismatch
        // with a signed value → 403 SignatureDoesNotMatch (a cross-browser presigned-PUT footgun).
        // fileSizeBytes is still validated against the 20 MB cap in UploadController before this call.
        val presignRequest = PutObjectPresignRequest.builder()
            .signatureDuration(Duration.ofMinutes(5))
            .putObjectRequest(
                PutObjectRequest.builder()
                    .bucket(properties.bucket)
                    .key(key)
                    .contentType(contentType)
                    .build()
            )
            .build()
        return s3Presigner.presignPutObject(presignRequest).url().toString()
    }

    override fun getPublicUrl(key: String): String = "${properties.publicUrl}/$key"

    @CircuitBreaker(name = "s3")
    @Bulkhead(name = "s3")
    override fun downloadObject(key: String): ByteArray {
        val request = GetObjectRequest.builder()
            .bucket(properties.bucket)
            .key(key)
            .build()
        return s3Client.getObject(request).readAllBytes()
    }

    @CircuitBreaker(name = "s3")
    @Bulkhead(name = "s3")
    override fun uploadObject(key: String, bytes: ByteArray, contentType: String) {
        val request = PutObjectRequest.builder()
            .bucket(properties.bucket)
            .key(key)
            .contentType(contentType)
            .contentLength(bytes.size.toLong())
            .build()
        s3Client.putObject(request, RequestBody.fromBytes(bytes))
    }

    @CircuitBreaker(name = "s3")
    @Bulkhead(name = "s3")
    override fun deleteObject(key: String) {
        val request = DeleteObjectRequest.builder()
            .bucket(properties.bucket)
            .key(key)
            .build()
        s3Client.deleteObject(request)
    }

    @CircuitBreaker(name = "s3")
    @Bulkhead(name = "s3")
    override fun verifyObjectExists(key: String): Boolean = try {
        s3Client.headObject(HeadObjectRequest.builder().bucket(properties.bucket).key(key).build())
        true
    } catch (e: S3Exception) {
        if (e.statusCode() == 404) false else throw e
    }

    @CircuitBreaker(name = "s3")
    @Bulkhead(name = "s3")
    override fun getObjectSize(key: String): Long? = try {
        s3Client.headObject(HeadObjectRequest.builder().bucket(properties.bucket).key(key).build())
            .contentLength()
    } catch (e: S3Exception) {
        if (e.statusCode() == 404) null else throw e
    }

    @CircuitBreaker(name = "s3")
    @Bulkhead(name = "s3")
    override fun getObjectEtag(key: String): String? = try {
        // S3 returns the etag wrapped in literal quote characters; strip them
        // so callers can use the value as a plain cache-key segment.
        s3Client.headObject(HeadObjectRequest.builder().bucket(properties.bucket).key(key).build())
            .eTag()?.trim('"')
    } catch (e: S3Exception) {
        if (e.statusCode() == 404) null else throw e
    }

    @CircuitBreaker(name = "s3")
    @Bulkhead(name = "s3")
    override fun downloadObjectRange(key: String, startByte: Long, endByte: Long): ByteArray {
        require(startByte >= 0 && endByte >= startByte) {
            "downloadObjectRange: invalid range [$startByte..$endByte]"
        }
        val request = GetObjectRequest.builder()
            .bucket(properties.bucket)
            .key(key)
            .range("bytes=$startByte-$endByte")
            .build()
        return s3Client.getObject(request).readAllBytes()
    }

    @CircuitBreaker(name = "s3")
    @Bulkhead(name = "s3")
    override fun uploadObjectToBucket(bucket: String, key: String, bytes: ByteArray, contentType: String) {
        require(bucket.isNotBlank()) { "uploadObjectToBucket: bucket must not be blank" }
        // F11: explicit SSE-AES256 directive. The audit seal bucket is a forensic
        // anchor; relying on bucket-level default encryption is not sufficient
        // since (a) Yandex Object Storage default-encryption settings can be
        // toggled per-bucket without code-side awareness, and (b) the
        // application code should be self-evidently correct under audit. The
        // overhead is identical (server-side, transparent to the client).
        val request = PutObjectRequest.builder()
            .bucket(bucket)
            .key(key)
            .contentType(contentType)
            .contentLength(bytes.size.toLong())
            .serverSideEncryption(ServerSideEncryption.AES256)
            .build()
        s3Client.putObject(request, RequestBody.fromBytes(bytes))
    }

    @CircuitBreaker(name = "s3")
    @Bulkhead(name = "s3")
    override fun verifyObjectExistsInBucket(bucket: String, key: String): Boolean {
        require(bucket.isNotBlank()) { "verifyObjectExistsInBucket: bucket must not be blank" }
        return try {
            s3Client.headObject(HeadObjectRequest.builder().bucket(bucket).key(key).build())
            true
        } catch (e: S3Exception) {
            if (e.statusCode() == 404) false else throw e
        }
    }

    @CircuitBreaker(name = "s3")
    @Bulkhead(name = "s3")
    override fun downloadObjectFromBucket(bucket: String, key: String): ByteArray {
        require(bucket.isNotBlank()) { "downloadObjectFromBucket: bucket must not be blank" }
        val request = GetObjectRequest.builder()
            .bucket(bucket)
            .key(key)
            .build()
        return s3Client.getObject(request).readAllBytes()
    }

    override fun listObjectKeys(bucket: String, prefix: String): List<String> {
        require(bucket.isNotBlank()) { "listObjectKeys: bucket must not be blank" }
        // F12: paginate. Without pagination the seal-continuity check silently
        // saw a truncated list at 1000 keys (~2.7 years of daily seals), which
        // would identify the wrong "latest" seal and produce false PITR-break
        // detections. listObjectsV2Paginator iterates all pages transparently.
        val request = ListObjectsV2Request.builder()
            .bucket(bucket)
            .prefix(prefix)
            .build()
        return s3Client.listObjectsV2Paginator(request)
            .stream()
            .flatMap { it.contents().stream() }
            .map { it.key() }
            .filter { it != null }
            .toList()
    }
}
