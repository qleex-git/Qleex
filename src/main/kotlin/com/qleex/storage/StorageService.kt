package com.qleex.storage

interface StorageService {
    fun generatePresignedUploadUrl(key: String, contentType: String, fileSizeBytes: Long): String
    fun getPublicUrl(key: String): String
    fun downloadObject(key: String): ByteArray
    fun uploadObject(key: String, bytes: ByteArray, contentType: String)
    fun deleteObject(key: String)

    /** Returns true if the object exists in the bucket (HeadObject). */
    fun verifyObjectExists(key: String): Boolean
}
