package com.qleex.storage

/**
 * Maps a public/CDN media URL back to the owning S3 object key, if (and only if)
 * the URL points at one of our own storage namespaces. Returns null for
 * third-party URLs (social-login avatars, malformed URLs) so callers never
 * attempt to delete an object the platform doesn't own.
 *
 * Extracted from `AccountDeletionService` so the admin avatar-delete path
 * (`AdminMasterContentService`) and account erasure share one implementation.
 */
object StorageKeys {
    private val KNOWN_PREFIXES = listOf("avatars/", "portfolio/")

    /** The full URL form is `https://<host>/<bucket>/<key>` (Yandex Object Storage) or
     *  `<scheme>://<cdn>/<key>` (CDN); either way the key begins with a known prefix. */
    fun extractKey(url: String): String? {
        for (prefix in KNOWN_PREFIXES) {
            val idx = url.indexOf("/$prefix")
            if (idx >= 0) return url.substring(idx + 1)
        }
        return null
    }
}
