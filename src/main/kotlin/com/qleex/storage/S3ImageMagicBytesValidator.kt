package com.qleex.storage

import com.github.benmanes.caffeine.cache.Caffeine
import com.qleex.common.exception.BusinessRuleException
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * M11 — magic-bytes validation at attach time.
 *
 * The presigned-URL upload only validates Content-Type, which S3 does not
 * enforce against the actual bytes. A polyglot file (e.g. SVG with embedded
 * JavaScript declared as image/jpeg) can pass the gate, be attached to a
 * portfolio entity, and be served publicly until the async
 * [com.qleex.masters.ImageProcessingHandler] catches it on the next outbox
 * tick.
 *
 * This validator closes that window. Call it during the attach controller
 * (e.g. `MasterPortfolioService.addPortfolioPhoto`) right after the
 * ownership + existence checks; it does a HEAD for the etag and a Range
 * GET for the first 12 bytes, then runs [ImageMagicBytes.isValidImage]
 * against the well-known JPEG/PNG/WebP signatures.
 *
 * Cache: (key, etag) → validated. Etag changes on overwrite, so a stale
 * positive hit cannot survive a malicious replacement at the same S3
 * key ACROSS REQUEST BOUNDARIES. TTL is 24h; 10k max entries keeps the
 * heap bounded under upload spikes.
 *
 * Concurrency note: the "HEAD → cache lookup → Range GET → put" sequence
 * is not CAS-guarded. Within a single JVM tick two threads racing on the
 * same key with the same etag would both miss the cache and both call
 * `downloadObjectRange`; whichever finishes first wins the `put`. This
 * is safe because the two reads see consistent bytes (same etag = same
 * object version). The async [com.qleex.masters.ImageProcessingHandler]
 * remains the authoritative check on the full-bytes pass — this layer
 * is the fast pre-attach gate, not the only line of defense.
 *
 * Counters: `storage.magic_bytes.{validated, cache_hit, rejected,
 * s3_read_failure}` with optional `reason` label for failures.
 */
@Component
class S3ImageMagicBytesValidator(
    private val storageService: StorageService,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // First 12 bytes are sufficient for every signature ImageMagicBytes
    // currently recognises (JPEG SOI, PNG header, WebP RIFF+WEBP at offset 8).
    // Range is inclusive on both ends → bytes=0-11 = 12 bytes.
    private val rangeEnd: Long = 11L

    private val validatedCache = Caffeine.newBuilder()
        .maximumSize(10_000)
        .expireAfterWrite(Duration.ofHours(24))
        .build<String, Boolean>()

    /**
     * Validate the object identified by [storageKey]. Throws
     * [BusinessRuleException] on magic-bytes mismatch so the attach
     * controller can surface a user-friendly error.
     *
     * S3 read failures fall through to the async pipeline (which will
     * do a full-bytes check) — we don't want a transient S3 blip to
     * block legitimate uploads.
     */
    fun validate(storageKey: String) {
        val etag = try {
            storageService.getObjectEtag(storageKey)
        } catch (e: Exception) {
            meterRegistry.counter(
                "storage.magic_bytes.s3_read_failure",
                "phase", "head", "reason", e::class.simpleName ?: "Exception",
            ).increment()
            log.warn("Magic-bytes validator HEAD failed for {}; falling through to async check: {}", storageKey, e.message)
            return
        }
        if (etag == null) {
            // Missing object — the caller's `verifyObjectExists` would
            // already have rejected; treating null etag as "skip" is
            // tightening, not loosening.
            log.debug("Magic-bytes validator skipped: no etag for {}", storageKey)
            return
        }

        val cacheKey = "$storageKey:$etag"
        if (validatedCache.getIfPresent(cacheKey) == true) {
            meterRegistry.counter("storage.magic_bytes.cache_hit").increment()
            return
        }

        val bytes = try {
            storageService.downloadObjectRange(storageKey, 0, rangeEnd)
        } catch (e: Exception) {
            meterRegistry.counter(
                "storage.magic_bytes.s3_read_failure",
                "phase", "range", "reason", e::class.simpleName ?: "Exception",
            ).increment()
            log.warn("Magic-bytes validator Range read failed for {}; falling through to async check: {}", storageKey, e.message)
            return
        }

        if (!ImageMagicBytes.isValidImage(bytes)) {
            meterRegistry.counter("storage.magic_bytes.rejected").increment()
            log.warn("Magic-bytes mismatch rejected at attach time: key={}", storageKey)
            throw BusinessRuleException("Файл не является изображением допустимого формата (JPEG, PNG или WebP)")
        }

        validatedCache.put(cacheKey, true)
        meterRegistry.counter("storage.magic_bytes.validated").increment()
    }

    /** Test-only seam — clear the in-memory cache between scenarios. */
    fun invalidateCacheForTests() {
        validatedCache.invalidateAll()
    }
}
