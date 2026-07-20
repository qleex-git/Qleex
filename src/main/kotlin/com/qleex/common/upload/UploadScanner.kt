package com.qleex.common.upload

/**
 * Antivirus scanning for bytes a user hands us directly (G13 of the client-import plan).
 *
 * Scope, honestly stated. The only upload the backend receives as bytes is the client-base import —
 * photos are uploaded straight to S3 with a presigned URL, validated by magic bytes at attach time
 * ([com.qleex.storage.S3ImageMagicBytesValidator]) and then RE-ENCODED by the image pipeline, which
 * destroys embedded payloads more thoroughly than a signature scan would. So this port covers the
 * import path, and images stay covered by re-encoding; wiring both to one scanner would be symmetry
 * for its own sake.
 *
 * What scanning here actually buys, since it is easy to overestimate: the import file is never
 * written to disk (`file-size-threshold` > `max-request-size`), never executed, never served back to
 * anyone, and read only through POI's [org.apache.poi.ss.usermodel.DataFormatter], which evaluates
 * neither formulas nor macros. The residual risk is a parser exploit and, more practically, a master
 * unknowingly carrying an infected file — which is worth telling them about.
 *
 * Default is [NoopUploadScanner]: no scanner, no silent pretence of one. Turn on
 * `app.uploads.scan.enabled` once a clamd is reachable — see `docs/runbooks/upload-scanning.md` for
 * why it does not live on the production VM today.
 */
interface UploadScanner {

    /**
     * @param bytes the complete upload; implementations must not retain it
     * @param context short label for logs and metrics (e.g. `client-import`), never file content
     */
    fun scan(bytes: ByteArray, context: String): ScanVerdict
}

sealed interface ScanVerdict {

    /** Scanned and found nothing. */
    data object Clean : ScanVerdict

    /** Scanned and matched a signature. [signature] is the scanner's own name for it. */
    data class Infected(val signature: String) : ScanVerdict

    /** No scanner is configured — the upload was not examined, and nobody should assume otherwise. */
    data object Skipped : ScanVerdict

    /**
     * A scanner is configured but did not answer (down, timed out, protocol error). Distinct from
     * [Skipped] on purpose: "we chose not to look" and "we meant to look and could not" are different
     * facts, and only the second one should be able to block an upload.
     */
    data class Unavailable(val reason: String) : ScanVerdict
}
