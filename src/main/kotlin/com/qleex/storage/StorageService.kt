package com.qleex.storage

interface StorageService {
    fun generatePresignedUploadUrl(key: String, contentType: String, fileSizeBytes: Long): String
    fun getPublicUrl(key: String): String
    fun downloadObject(key: String): ByteArray
    fun uploadObject(key: String, bytes: ByteArray, contentType: String)
    fun deleteObject(key: String)

    /** Returns true if the object exists in the bucket (HeadObject). */
    fun verifyObjectExists(key: String): Boolean

    /**
     * Returns the object's content length in bytes, or null if the key does not exist.
     * Used to gate downstream `downloadObject` calls against attacker-uploaded objects
     * that exceed the presigned-URL claimed size — S3 does not enforce content-length
     * on presigned PUTs, so a 5 MB-sized presign can accept arbitrarily large bodies.
     */
    fun getObjectSize(key: String): Long?

    /**
     * Returns the object's etag (without surrounding quotes), or null if absent.
     * Used by [S3ImageMagicBytesValidator] as the cache key — etag changes when
     * the object is overwritten, so a stale "validated" cache hit can't survive
     * a malicious re-upload to the same key.
     */
    fun getObjectEtag(key: String): String?

    /**
     * Download bytes [startByte..endByte] inclusive (S3 Range request).
     * Used by [S3ImageMagicBytesValidator] to read only the first ~12 bytes of an
     * object for magic-bytes validation, avoiding a full-object download for a
     * 5 MB image when we only need the signature.
     */
    fun downloadObjectRange(key: String, startByte: Long, endByte: Long): ByteArray

    // ── Bucket-explicit overloads (W3 audit-fix Sec H1) ────────────────
    // Audit seal должен писать в отдельный private bucket (не media), чтобы forensic anchor
    // не оказался в публичном CDN. Вместо отдельного S3Client для каждого bucket — параметризуем.

    /** Upload в указанный bucket. Использует тот же S3Client (один IAM key для всех bucket'ов). */
    fun uploadObjectToBucket(bucket: String, key: String, bytes: ByteArray, contentType: String)

    /** Download из указанного bucket. */
    fun downloadObjectFromBucket(bucket: String, key: String): ByteArray

    /** True если объект существует в указанном bucket. */
    fun verifyObjectExistsInBucket(bucket: String, key: String): Boolean

    /**
     * List object keys в bucket с заданным prefix. Лимит 1000 (S3 listObjectsV2 page).
     * Pagination оставлена за scope MVP — для audit-heads (1 файл/день) хватает.
     */
    fun listObjectKeys(bucket: String, prefix: String): List<String>
}
