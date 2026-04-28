package com.qleex.storage

interface StorageService {
    fun generatePresignedUploadUrl(key: String, contentType: String, fileSizeBytes: Long): String
    fun getPublicUrl(key: String): String
    fun downloadObject(key: String): ByteArray
    fun uploadObject(key: String, bytes: ByteArray, contentType: String)
    fun deleteObject(key: String)

    /** Returns true if the object exists in the bucket (HeadObject). */
    fun verifyObjectExists(key: String): Boolean

    // ── Bucket-explicit overloads (W3 audit-fix Sec H1) ────────────────
    // Audit seal должен писать в отдельный private bucket (не media), чтобы forensic anchor
    // не оказался в публичном CDN. Вместо отдельного S3Client для каждого bucket — параметризуем.

    /** Upload в указанный bucket. Использует тот же S3Client (один IAM key для всех bucket'ов). */
    fun uploadObjectToBucket(bucket: String, key: String, bytes: ByteArray, contentType: String)

    /** Download из указанного bucket. */
    fun downloadObjectFromBucket(bucket: String, key: String): ByteArray

    /**
     * List object keys в bucket с заданным prefix. Лимит 1000 (S3 listObjectsV2 page).
     * Pagination оставлена за scope MVP — для audit-heads (1 файл/день) хватает.
     */
    fun listObjectKeys(bucket: String, prefix: String): List<String>
}
